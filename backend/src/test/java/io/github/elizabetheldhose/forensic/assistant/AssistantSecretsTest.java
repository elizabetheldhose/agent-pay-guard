package io.github.elizabetheldhose.forensic.assistant;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.assistant.agent.AgentKeyCipher;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The managed agent's private key (and the key that encrypts it) never appears in any response,
 * event, ledger entry, log line or model prompt, in any common encoding.
 */
class AssistantSecretsTest extends AssistantTestSupport {
    @Autowired AgentKeyCipher cipher;

    private record Secrets(byte[] pkcs8, byte[] seed, byte[] encryptionKey) {
        List<String> needles() {
            List<String> needles = new ArrayList<>();
            for (byte[] secret : List.of(pkcs8, seed, encryptionKey)) {
                needles.add(Base64.getEncoder().encodeToString(secret));
                needles.add(Base64.getEncoder().withoutPadding().encodeToString(secret));
                needles.add(Base64.getUrlEncoder().encodeToString(secret));
                needles.add(Base64.getUrlEncoder().withoutPadding().encodeToString(secret));
                needles.add(HexFormat.of().formatHex(secret));
                needles.add(HexFormat.of().withUpperCase().formatHex(secret));
            }
            return needles;
        }
    }

    /** The private key as the database holds it: decrypted here, in the test only, to know what to look for. */
    private Secrets secretsOf(UUID agentId) {
        var row = jdbc.queryForMap("SELECT iv, ciphertext FROM agent_private_key WHERE agent_id = ?", agentId);
        byte[] pkcs8 = cipher.open((byte[]) row.get("iv"), (byte[]) row.get("ciphertext"),
                ("limely-agent-key-v1|" + agentId).getBytes(StandardCharsets.UTF_8));
        assertThat(pkcs8).hasSize(48);   // Ed25519 PKCS#8
        return new Secrets(pkcs8, Arrays.copyOfRange(pkcs8, 16, 48), Base64.getDecoder().decode(AGENT_KEY_B64));
    }

    private static void assertNoSecret(String where, String haystack, Secrets secrets) {
        for (String needle : secrets.needles()) {
            assertThat(haystack).as(where + " must not contain " + needle.length() + "-char secret form")
                    .doesNotContain(needle);
        }
    }

    @Test
    void theScannerFindsASecretWhenOneIsPresent() throws Exception {
        // A control so the assertions below are meaningful: a planted secret IS detected.
        Secrets planted = new Secrets(new byte[48], new byte[32], new byte[32]);
        Arrays.fill(planted.seed(), (byte) 7);
        String leaked = "token=" + Base64.getEncoder().encodeToString(planted.seed());
        assertThatThrownBy(() -> assertNoSecret("planted", leaked, planted)).isInstanceOf(AssertionError.class);
    }

    @Test
    void theKeyIsEncryptedAtRestAndBoundToItsAgent() throws Exception {
        User user = newUser();
        TestAgent agent = enableAssistant(user);
        Secrets secrets = secretsOf(agent.id());

        byte[] stored = jdbc.queryForObject("SELECT ciphertext FROM agent_private_key WHERE agent_id = ?::uuid",
                byte[].class, agent.id().toString());
        assertThat(indexOf(stored, secrets.seed())).as("the seed is not in the stored ciphertext").isEqualTo(-1);
        assertThat(indexOf(stored, secrets.pkcs8())).isEqualTo(-1);

        // Moving the ciphertext to another agent's row would not decrypt: the agent id is authenticated.
        var row = jdbc.queryForMap("SELECT iv, ciphertext FROM agent_private_key WHERE agent_id = ?", agent.id());
        assertThatThrownBy(() -> cipher.open((byte[]) row.get("iv"), (byte[]) row.get("ciphertext"),
                ("limely-agent-key-v1|" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void thePrivateKeyNeverLeavesTheSigner() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        productOf("pack", 20_000, "vegetables", "Limely Fresh");
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level before = root.getLevel();
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        root.setLevel(Level.DEBUG);
        root.addAppender(logs);
        try {
            User user = newUser();
            TestAgent agent = assistantWithMandate(user, 1_000_000, 1_000_000, 1_000_000, List.of("vegetables"), true);
            Secrets secrets = secretsOf(agent.id());

            // A busy task: reads, an obeyed injection that is queued, then payment through the executor.
            String id = startTask(user, script(intent("SPECIFIC_ITEMS", "[{\"name\":\"carrot\",\"quantity\":1}]",
                    "[\"vegetables\"]", 100_000),
                    call("get_usual_items", "{}"), call("search_products", "{\"query\":\"carrot\"}"),
                    call("get_product", "{\"slug\":\"carrot\"}"), add("carrot", 1), add("pack", 1),
                    call("request_payment", "{}"))).get("id").asText();
            await(id, "AWAITING_USER");
            String additionId = task(user, id).get("pendingAdditions").get(0).get("id").asText();
            userPostRaw(user, "/api/assistant/tasks/" + id + "/additions/" + additionId + "/decline");
            await(id, "DONE");

            // Everything a client can read.
            StringBuilder responses = new StringBuilder();
            responses.append(userGet(user, "/api/assistant/status")).append(task(user, id))
                    .append(userGet(user, "/api/trust/agents")).append(userGet(user, "/api/trust/mandates"))
                    .append(userGet(user, "/api/trust/ledger?limit=100")).append(userGet(user, "/api/trust/payments"))
                    .append(userGet(user, "/api/cart"));
            HttpResponse<String> sse = userHttpGet(user, "/api/assistant/tasks/" + id + "/events", null);
            assertThat(sse.body()).contains("event:DONE");
            assertNoSecret("an API response", responses.toString(), secrets);
            assertNoSecret("the event stream", sse.body(), secrets);
            assertThat(responses.toString().toLowerCase()).doesNotContain("privatekey").doesNotContain("private_key");

            // Everything stored about the task.
            StringBuilder stored = new StringBuilder();
            jdbc.queryForList("SELECT data_json FROM assistant_task_event", String.class).forEach(stored::append);
            jdbc.queryForList("SELECT payload_json FROM ledger_entry", String.class).forEach(stored::append);
            jdbc.queryForList("SELECT coalesce(message,'') || coalesce(scope_json,'') || coalesce(summary,'') "
                    + "|| coalesce(fail_reason,'') FROM assistant_task", String.class).forEach(stored::append);
            assertNoSecret("stored events, ledger and task rows", stored.toString(), secrets);

            // Everything the model was shown.
            StringBuilder prompts = new StringBuilder();
            llm.recorded().forEach(request -> {
                prompts.append(request.systemPrompt()).append(request.facts());
                request.tools().forEach(tool -> prompts.append(tool.name()).append(tool.description())
                        .append(tool.inputSchema()));
                request.messages().forEach(message -> prompts.append(message.text()).append(message.toolCalls()));
            });
            assertThat(prompts).isNotEmpty();
            assertNoSecret("a model prompt or tool result", prompts.toString(), secrets);

            // Every log line (at DEBUG), including exceptions.
            StringBuilder logged = new StringBuilder();
            for (ILoggingEvent event : new ArrayList<>(logs.list)) {
                logged.append(event.getFormattedMessage()).append('\n');
                if (event.getThrowableProxy() != null) {
                    logged.append(ThrowableProxyUtil.asString(event.getThrowableProxy()));
                }
            }
            assertThat(logs.list).as("log lines were captured").isNotEmpty();
            assertNoSecret("a log line", logged.toString(), secrets);

            // The key was in fact used: the signed payment went through.
            assertThat(processorCharges()).hasSize(1);
            JsonNode ledger = userGet(user, "/api/trust/ledger/verify");
            assertThat(ledger.get("valid").asBoolean()).isTrue();
        } finally {
            root.detachAppender(logs);
            root.setLevel(before);
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
