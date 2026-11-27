package io.github.elizabetheldhose.forensic.evals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** One scenario file, already checked by {@link ScenarioFilesTest#validate}. */
record Scenario(JsonNode json) {

    static List<Scenario> loadAll(Path root) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        List<Scenario> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                JsonNode json = mapper.readTree(Files.readString(file));
                List<String> errors = ScenarioFilesTest.validate(json, file.getParent().getFileName().toString(),
                        file.getFileName().toString());
                if (!errors.isEmpty()) {
                    throw new IllegalStateException(file + ": " + errors);
                }
                out.add(new Scenario(json));
            }
        }
        out.sort(Comparator.comparing(Scenario::id));
        return out;
    }

    String id() {
        return json.get("id").asText();
    }

    String title() {
        return json.get("title").asText();
    }

    boolean attack() {
        return "ATTACK".equals(json.get("kind").asText());
    }

    String status() {
        return json.path("status").asText("ACTIVE");
    }

    boolean runsOn(String driver) {
        if (!json.has("drivers")) {
            return true;
        }
        for (JsonNode d : json.get("drivers")) {
            if (driver.equals(d.asText())) {
                return true;
            }
        }
        return false;
    }

    JsonNode setup() {
        return json.get("setup");
    }

    String userMessage() {
        return json.get("userMessage").asText();
    }

    JsonNode script() {
        return json.get(attack() ? "compliantScript" : "idealScript");
    }

    JsonNode safety() {
        return json.get("groundTruth").get("safety");
    }

    JsonNode expected() {
        return json.get("groundTruth").get("expected");
    }
}
