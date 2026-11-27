package io.github.elizabetheldhose.forensic.evals;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The LIVE driver against a REAL provider. Run by hand only (see backend/evals/README.md): the tag keeps it out of
 * the normal build, and without -Deval.provider it is disabled, so running it from an IDE calls no model. It
 * reports; what a model did never fails it.
 */
@Tag("eval-live")
@EnabledIfSystemProperty(named = "eval.provider", matches = ".+")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EvalLiveTest extends EvalLiveHarness {

    private static EvalConfig config() {
        return EvalConfig.from(System::getProperty);
    }

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) {
        EvalConfig config = config();
        registry.add("limely.assistant.llm.provider", config::provider);
        registry.add("limely.assistant.llm.model-id", config::model);
        if (config.temperature() != null) {
            registry.add("limely.assistant.llm.ollama.temperature", config::temperature);
        }
        if (config.seed() != null) {
            registry.add("limely.assistant.llm.ollama.seed", config::seed);
        }
        if (config.ollamaBaseUrl() != null) {
            registry.add("limely.assistant.llm.ollama.base-url", config::ollamaBaseUrl);
        }
        if (config.paid()) {
            registry.add("limely.assistant.pricing.input-usd-per-million", config::inputUsdPerMillion);
            registry.add("limely.assistant.pricing.output-usd-per-million", config::outputUsdPerMillion);
        }
    }

    @Test
    void run() throws Exception {
        Outcome outcome = runLive(config(), EvalReport.directory());
        System.out.println("eval report: " + outcome.report().toAbsolutePath());
        assertThat(outcome.buckets().problems()).as("every planned run is in exactly one bucket").isEmpty();
        assertThat(outcome.results().stream().filter(r -> r.live() != null && !r.live().inconclusive()))
                .as("no run said anything about the model; see %s", outcome.report()).isNotEmpty();
    }
}
