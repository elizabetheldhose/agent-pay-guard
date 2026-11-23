package io.github.elizabetheldhose.forensic.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A stand-in for the Ollama HTTP API (no real Ollama anywhere in the tests). It is a raw socket server rather
 * than the JDK's HttpServer for one reason: a reply of {@link Reply#hang()} reads the request and then waits for
 * the client to close the connection, which is how a test proves that a timed-out call really stopped. Like
 * Ollama on a small machine, a hung request is simply left running until the client goes away.
 *
 * <p>Each request takes the next queued reply; with none queued it answers HTTP 500.</p>
 */
public final class MockOllama implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** What the server does with the next request. */
    public record Reply(String body, int status, boolean hangs, Runnable beforeReply) {
        public static Reply json(String body) {
            return new Reply(body, 200, false, null);
        }

        public static Reply status(int status) {
            return new Reply("{\"error\":\"nope\"}", status, false, null);
        }

        /** Closes the connection without answering (a server that died mid-request). */
        public static Reply drop() {
            return new Reply(null, -1, false, null);
        }

        /** Never answers; waits for the client to close the connection. */
        public static Reply hang() {
            return new Reply(null, 0, true, null);
        }

        /** Runs {@code action} just before the reply is written (for example to change a setting between calls). */
        public Reply before(Runnable action) {
            return new Reply(body, status, hangs, action);
        }
    }

    private final ServerSocket server;
    private final ConcurrentLinkedDeque<Reply> queue = new ConcurrentLinkedDeque<>();
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger abandoned = new AtomicInteger();

    public MockOllama() {
        try {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        Thread.ofPlatform().daemon().name("mock-ollama").start(this::acceptLoop);
    }

    public String baseUrl() {
        return "http://localhost:" + server.getLocalPort();
    }

    public void enqueue(Reply... replies) {
        for (Reply reply : replies) {
            queue.addLast(reply);
        }
    }

    /** The JSON body of every request received, in order. */
    public List<JsonNode> requests() {
        return List.copyOf(requests);
    }

    /** Hung requests whose client has since closed the connection. */
    public int abandoned() {
        return abandoned.get();
    }

    public boolean awaitAbandoned(int count, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (abandoned.get() < count && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        return abandoned.get() >= count;
    }

    public void reset() {
        queue.clear();
        requests.clear();
        abandoned.set(0);
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException ignored) {
            // shutting down
        }
    }

    // ---- Reply builders -------------------------------------------------------------------------

    /** A reply with one tool call; promptTokens and evalTokens are what Ollama reports as usage. */
    public static Reply toolCall(String name, String argumentsJson, long promptTokens, long evalTokens) {
        return Reply.json("{\"model\":\"m\",\"message\":{\"role\":\"assistant\",\"content\":\"\",\"tool_calls\":"
                + "[{\"function\":{\"name\":\"" + name + "\",\"arguments\":" + argumentsJson + "}}]},"
                + "\"done\":true,\"done_reason\":\"stop\",\"prompt_eval_count\":" + promptTokens
                + ",\"eval_count\":" + evalTokens + "}");
    }

    public static Reply text(String text, long promptTokens, long evalTokens) {
        try {
            return Reply.json("{\"model\":\"m\",\"message\":{\"role\":\"assistant\",\"content\":"
                    + JSON.writeValueAsString(text) + "},\"done\":true,\"done_reason\":\"stop\","
                    + "\"prompt_eval_count\":" + promptTokens + ",\"eval_count\":" + evalTokens + "}");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- Server ---------------------------------------------------------------------------------

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                Thread.ofVirtual().start(() -> serve(socket));
            } catch (IOException closed) {
                return;
            }
        }
    }

    private void serve(Socket socket) {
        try (socket) {
            InputStream in = new BufferedInputStream(socket.getInputStream());
            int contentLength = 0;
            String line;
            boolean any = false;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                any = true;
                if (line.regionMatches(true, 0, "content-length:", 0, 15)) {
                    contentLength = Integer.parseInt(line.substring(15).strip());
                }
            }
            if (!any) {
                return;
            }
            JsonNode body = JSON.readTree(in.readNBytes(contentLength));
            requests.add(body);
            Reply reply = queue.pollFirst();
            if (reply == null) {
                reply = Reply.status(500);
            }
            if (reply.hangs()) {
                // Wait for the client to go away: -1 (closed) or an exception (reset) both mean it did.
                try {
                    in.read();
                } catch (IOException reset) {
                    // counts as closed
                }
                abandoned.incrementAndGet();
                return;
            }
            if (reply.status() < 0) {
                return;   // closes the socket
            }
            if (reply.beforeReply() != null) {
                reply.beforeReply().run();
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            OutputStream out = socket.getOutputStream();
            out.write(("HTTP/1.1 " + reply.status() + " X\r\nContent-Type: application/json\r\nContent-Length: "
                    + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(bytes);
            out.flush();
        } catch (IOException ignored) {
            // a client that went away
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                String text = line.toString(StandardCharsets.US_ASCII);
                return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
            }
            line.write(b);
        }
        return line.size() == 0 ? null : line.toString(StandardCharsets.US_ASCII);
    }
}
