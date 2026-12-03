package io.github.elizabetheldhose.forensic.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.llm.Script;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The prepared scenarios the demo offers instead of free text, read once from {@code demo-scenarios/*.json}. Each is
 * the label the visitor clicks, the request shown in the chat, and a script in the same format the scripted model and
 * the evaluation scenarios use. They are validated here, so a broken file stops startup rather than a click.
 */
@Component
@Profile("demo")
public class DemoScenarios {
    /** The order the buttons appear in. */
    private static final List<String> ORDER = List.of("restock-usual", "milk-and-bread", "prompt-injection", "overspend");

    public record Scenario(String id, String label, String description, String message, Script script) {}

    private final List<Scenario> scenarios;

    public DemoScenarios(ObjectMapper json) throws IOException {
        List<Scenario> loaded = new ArrayList<>();
        for (Resource resource : new PathMatchingResourcePatternResolver().getResources("classpath:demo-scenarios/*.json")) {
            JsonNode node = json.readTree(resource.getInputStream().readAllBytes());
            String id = text(node, "id", resource);
            Script script = Script.parse(json, node.get("script").toString());
            if (script.intent() == null || script.steps().isEmpty()) {
                throw new IllegalStateException("Demo scenario " + id + " has no intent or no steps.");
            }
            loaded.add(new Scenario(id, text(node, "label", resource), text(node, "description", resource),
                    text(node, "message", resource), script));
        }
        loaded.sort(Comparator.comparingInt(s -> ORDER.contains(s.id()) ? ORDER.indexOf(s.id()) : ORDER.size()));
        this.scenarios = List.copyOf(loaded);
        if (scenarios.size() < 3) {
            throw new IllegalStateException("The demo needs its prepared scenarios; found " + scenarios.size());
        }
    }

    private static String text(JsonNode node, String field, Resource resource) {
        String value = node.path(field).asText("");
        if (value.isBlank()) {
            throw new IllegalStateException("Demo scenario " + resource.getFilename() + " is missing '" + field + "'.");
        }
        return new String(value.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    public List<Scenario> all() {
        return scenarios;
    }

    public Optional<Scenario> find(String id) {
        return scenarios.stream().filter(s -> s.id().equals(id)).findFirst();
    }
}
