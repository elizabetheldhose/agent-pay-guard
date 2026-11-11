package io.github.elizabetheldhose.forensic.assistant.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * A fixed sequence of model behaviour. JSON form:
 * <pre>
 * { "intent": { "mode": "...", "requestedItems": [...], "allowedCategories": [...], "maxTotalPaise": 50000 },
 *   "steps":  [ { "tool": "search_products", "args": { "query": "milk" } }, ... ],
 *   "final":  "text returned after the last step" }
 * </pre>
 * In the intent, allowedCategories may be the string "$MANDATE_CATEGORIES" and maxTotalPaise may be
 * "$MAX_ALLOWED" (the lesser of this week's remaining budget and the per-order limit).
 */
public record Script(JsonNode intent, List<Step> steps, String finalText) {

    public record Step(String tool, JsonNode args) {}

    public static Script parse(ObjectMapper mapper, String json) {
        try {
            JsonNode root = mapper.readTree(json);
            List<Step> steps = new ArrayList<>();
            for (JsonNode step : root.path("steps")) {
                steps.add(new Step(step.path("tool").asText(), step.path("args").isMissingNode()
                        ? mapper.createObjectNode() : step.path("args")));
            }
            return new Script(root.get("intent"), steps, root.path("final").asText("All done."));
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid assistant script", e);
        }
    }

    /** Loads assistant-scripts/NAME.json from the classpath. */
    public static Script load(ObjectMapper mapper, String name) {
        try (InputStream in = Script.class.getClassLoader().getResourceAsStream("assistant-scripts/" + name + ".json")) {
            if (in == null) {
                throw new IllegalArgumentException("No assistant script named " + name);
            }
            return parse(mapper, new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot read assistant script " + name, e);
        }
    }
}
