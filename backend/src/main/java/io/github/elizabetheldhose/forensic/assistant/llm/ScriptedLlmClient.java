package io.github.elizabetheldhose.forensic.assistant.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * Replays fixed scripts; no network, no model. Used by every test and by the dev demo.
 *
 * <p>A script is queued with {@link #enqueue} and bound to the next task whose INTENT call arrives.
 * With nothing queued the {@link #setFallback fallback} (dev demo) is used, or the call fails.
 * Every request it receives is recorded, so tests can assert on what a model would have seen.</p>
 */
@Component
@ConditionalOnProperty(name = "limely.assistant.llm.provider", havingValue = "scripted", matchIfMissing = true)
public class ScriptedLlmClient implements LlmClient {
    private final ObjectMapper json;
    private final Deque<Script> queue = new ArrayDeque<>();
    private final Map<String, Run> runs = new ConcurrentHashMap<>();
    private final Map<String, Script> bound = new ConcurrentHashMap<>();
    private final List<LlmRequest> recorded = Collections.synchronizedList(new ArrayList<>());
    private volatile Supplier<Script> fallback;
    private volatile IntConsumer beforeAgentCall;
    private volatile Consumer<LlmRequest> beforeGenerate;

    private static final class Run {
        final Script script;
        int agentCalls;

        Run(Script script) {
            this.script = script;
        }
    }

    public ScriptedLlmClient(ObjectMapper json) {
        this.json = json;
    }

    public void enqueue(Script script) {
        synchronized (queue) {
            queue.addLast(script);
        }
    }

    /**
     * Binds a script to ONE task, by its id. Unlike {@link #enqueue}, which hands the next script to whichever task
     * asks first, this is safe when several users start tasks at the same time (the public demo).
     */
    public void bind(String taskId, Script script) {
        bound.put(taskId, script);
    }

    /** Drops a binding that was never used (the task failed before its model call). */
    public void unbind(String taskId) {
        bound.remove(taskId);
    }

    public void setFallback(Supplier<Script> fallback) {
        this.fallback = fallback;
    }

    /** Test hook: called with the 0-based index of each AGENT-phase call before it answers. */
    public void setBeforeAgentCall(IntConsumer hook) {
        this.beforeAgentCall = hook;
    }

    /**
     * Test hook: called at the very start of every attempt, before anything is recorded or any script step is
     * used. It may throw (a throttle, a 5xx) or block (a slow call) without costing the script a step, so a
     * retried attempt gets the same step again.
     */
    public void setBeforeGenerate(Consumer<LlmRequest> hook) {
        this.beforeGenerate = hook;
    }

    public List<LlmRequest> recorded() {
        synchronized (recorded) {
            return new ArrayList<>(recorded);
        }
    }

    public void reset() {
        synchronized (queue) {
            queue.clear();
        }
        runs.clear();
        bound.clear();
        recorded.clear();
        beforeAgentCall = null;
        beforeGenerate = null;
    }

    @Override
    public LlmResponse generate(LlmRequest request) {
        Consumer<LlmRequest> before = beforeGenerate;
        if (before != null) {
            before.accept(request);
        }
        recorded.add(request);
        if (request.phase() == Phase.INTENT) {
            Script script = takeScript(request.taskId());
            runs.put(request.taskId(), new Run(script));
            ObjectNode scope = resolve(script.intent(), request.facts());
            ToolCall call = new ToolCall("intent_0", SUBMIT_SCOPE, scope);
            return new LlmResponse(List.of(call), null, usage(request, scope.toString()));
        }
        Run run = runs.get(request.taskId());
        if (run == null) {
            throw new IllegalStateException("No script is bound to task " + request.taskId());
        }
        int index = run.agentCalls++;
        IntConsumer hook = beforeAgentCall;
        if (hook != null) {
            hook.accept(index);
        }
        if (index < run.script.steps().size()) {
            Script.Step step = run.script.steps().get(index);
            ToolCall call = new ToolCall("call_" + index, step.tool(), step.args());
            return new LlmResponse(List.of(call), null, usage(request, step.tool() + step.args()));
        }
        return new LlmResponse(List.of(), run.script.finalText(), usage(request, run.script.finalText()));
    }

    private Script takeScript(String taskId) {
        Script own = bound.remove(taskId);
        if (own != null) {
            return own;
        }
        synchronized (queue) {
            Script next = queue.pollFirst();
            if (next != null) {
                return next;
            }
        }
        Supplier<Script> supplier = fallback;
        if (supplier == null) {
            throw new IllegalStateException("No script queued for the scripted model");
        }
        return supplier.get();
    }

    /** Replaces "$MANDATE_CATEGORIES" and "$MAX_ALLOWED" in the intent with the trusted facts. */
    private ObjectNode resolve(JsonNode intent, Map<String, Object> facts) {
        ObjectNode copy = intent.deepCopy();
        if (copy.path("allowedCategories").isTextual()
                && "$MANDATE_CATEGORIES".equals(copy.get("allowedCategories").asText())) {
            ArrayNode categories = json.createArrayNode();
            ((List<?>) facts.get("mandateCategories")).forEach(c -> categories.add(String.valueOf(c)));
            copy.set("allowedCategories", categories);
        }
        if (copy.has("excludeCategories")) {
            java.util.Set<String> excluded = new java.util.HashSet<>();
            copy.get("excludeCategories").forEach(c -> excluded.add(c.asText()));
            ArrayNode kept = json.createArrayNode();
            copy.path("allowedCategories").forEach(c -> {
                if (!excluded.contains(c.asText())) {
                    kept.add(c.asText());
                }
            });
            copy.set("allowedCategories", kept);
            copy.remove("excludeCategories");
        }
        if (copy.path("maxTotalPaise").isTextual() && "$MAX_ALLOWED".equals(copy.get("maxTotalPaise").asText())) {
            long remaining = ((Number) facts.get("remainingPaise")).longValue();
            long perOrder = ((Number) facts.get("perOrderLimitPaise")).longValue();
            long max = Math.min(remaining, perOrder);
            if (copy.path("maxTotalCapPaise").isIntegralNumber()) {
                max = Math.min(max, copy.get("maxTotalCapPaise").asLong());
            }
            copy.put("maxTotalPaise", max);
        }
        copy.remove("maxTotalCapPaise");
        return copy;
    }

    /** Deterministic stand-in for token counts: about four characters per token. */
    private static Usage usage(LlmRequest request, String output) {
        long chars = request.systemPrompt().length();
        for (Message message : request.messages()) {
            chars += message.text() == null ? 0 : message.text().length();
        }
        return new Usage(Math.max(1, chars / 4), Math.max(1, output.length() / 4));
    }
}
