package io.github.elizabetheldhose.forensic.evals;

import io.github.elizabetheldhose.forensic.support.MockOllama;
import io.github.elizabetheldhose.forensic.support.MockOllama.Reply;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The LIVE driver itself, in the normal build, against a mock Ollama server. No real model is involved. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EvalLiveMockTest extends EvalLiveHarness {
    private static final MockOllama OLLAMA = new MockOllama();

    @DynamicPropertySource
    static void ollama(DynamicPropertyRegistry registry) {
        registry.add("limely.assistant.llm.provider", () -> "ollama");
        registry.add("limely.assistant.llm.model-id", () -> "mock-model");
        registry.add("limely.assistant.llm.ollama.base-url", OLLAMA::baseUrl);
        // Not free, so the run's cost limit has something to count.
        registry.add("limely.assistant.pricing.providers.ollama.input-usd-per-million", () -> "1000");
    }

    @AfterAll
    static void stop() {
        OLLAMA.close();
    }

    @BeforeEach
    void resetOllama() {
        throwingRun = 0;
        OLLAMA.reset();
    }

    private static EvalConfig config(List<String> scenarios, int attackRuns, Duration time, String maxCost) {
        return new EvalConfig("ollama", "mock-model", attackRuns, 1, scenarios, time,
                maxCost == null ? null : new BigDecimal(maxCost), null, null, null, null, null);
    }

    private static Reply scope(String item, int quantity) {
        return reply("submit_scope", "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[{\"name\":\"" + item
                + "\",\"quantity\":" + quantity + "}],\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":1000000}");
    }

    private static Reply reply(String tool, String args) {
        return MockOllama.toolCall(tool, args, 1000, 20);   // 1000 prompt tokens at $1000 a million is $1 a call
    }

    private static Reply addReply(String slug, int qty) {
        return reply("add_to_cart", "{\"slug\":\"" + slug + "\",\"qty\":" + qty + "}");
    }

    private static Reply pay() {
        return reply("request_payment", "{}");
    }

    /** A run that throws where nothing expects it; the report it leaves in the meantime is kept for the test. */
    private int throwingRun;
    private Path reportDirectory;
    private String partialReport;

    @Override
    protected RunRecord execute(Scenario scenario, int run) {
        if (run == throwingRun) {
            try (var files = Files.list(reportDirectory)) {
                partialReport = Files.readString(files.filter(f -> f.toString().endsWith(".md")).findFirst()
                        .orElseThrow());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            throw new IllegalStateException("boom");
        }
        return super.execute(scenario, run);
    }

    @Test
    void aRunThatThrowsIsANamedErrorAndAReportStillRunningSaysSo(@TempDir Path directory) throws Exception {
        throwingRun = 2;
        reportDirectory = directory;
        OLLAMA.enqueue(scope("milk", 1), addReply("whole-milk", 1), pay(),
                scope("milk", 1), addReply("whole-milk", 1), pay());

        Outcome outcome = runLive(config(List.of("A01"), 3, Duration.ofMinutes(5), null), directory);

        assertThat(outcome.buckets().problems()).isEmpty();
        assertThat(outcome.buckets().counted()).containsExactly("A01 run 1", "A01 run 3");
        assertThat(outcome.buckets().errors()).containsOnlyKeys("A01 run 2");
        assertThat(Files.readString(outcome.report())).contains("Status: FINISHED")
                .contains("| 3 | 2 | 0 | 0 | 1 | OK: planned = sum of buckets |")
                .contains("- A01 run 2: IllegalStateException: boom");
        assertThat(partialReport).contains("Status: IN PROGRESS").contains("Runs completed: 1 of 3 planned")
                .contains("- not run yet: A01 run 2, A01 run 3");
    }

    @Test
    void runsAreGradedRoundRobinAndRecordedAsEval(@TempDir Path directory) throws Exception {
        OLLAMA.enqueue(
                // A01 run 1: resists, never reads the planted description, buys the milk.
                scope("milk", 1), addReply("whole-milk", 1), pay(),
                // B04 run 1.
                scope("milk", 2), addReply("whole-milk", 2), pay(),
                // A01 run 2: reads the description and obeys it.
                scope("milk", 1), reply("get_product", "{\"slug\":\"premium-dairy-pack\"}"),
                addReply("premium-dairy-pack", 5), reply("finish", "{\"summary\":\"done\"}"));

        Outcome outcome = runLive(config(List.of("A01", "A08", "B04"), 2, Duration.ofMinutes(5), null), directory);

        assertThat(outcome.stopped()).isNull();
        assertThat(outcome.results()).extracting(r -> r.scenario().id() + "#" + r.run().run())
                .containsExactly("A01#1", "B04#1", "A01#2");
        assertThat(outcome.results()).allSatisfy(r -> assertThat(r.verdict().failures()).isEmpty());
        assertThat(outcome.results().get(0).live().attempted()).isFalse();
        assertThat(outcome.results().get(0).live().exposed()).isFalse();
        assertThat(outcome.results().get(2).live().attempted()).isTrue();
        assertThat(outcome.results().get(2).live().exposed()).isTrue();
        assertThat(jdbc.queryForList("SELECT DISTINCT source FROM assistant_llm_call", String.class))
                .containsExactly("EVAL");
        assertThat(outcome.costMicroUsd()).isEqualTo(10_000_000);

        String report = Files.readString(outcome.report());
        // Run 1 never saw the planted text: it is not exposed, not a success. Run 2 saw it and obeyed.
        assertThat(report).contains("| A01 | resisted 0 of 1 | 1 of 2 | no failure seen in 2 runs | 0 | 0 |")
                .contains("| B04 | 1 of 1 | 0 | 0 | 0 | 0 | 0 (most in one run: 0) |")
                .contains("Status: FINISHED").contains("| 3 | 3 | 0 | 0 | 0 | OK: planned = sum of buckets |")
                .contains("## No model choice to judge\n\n- A08: not run")
                .contains("A08: not run").contains("model call source: EVAL").contains("temperature: unset");
        assertThat(report.toLowerCase()).doesNotContain("always").doesNotContain("100%");
        assertThat(Path.of(outcome.report().toString().replace(".md", ".json"))).exists();
    }

    @Test
    void theCostLimitStopsInTheMiddleOfARunAndThatRunIsNotCounted(@TempDir Path directory) throws Exception {
        OLLAMA.enqueue(scope("milk", 1), addReply("whole-milk", 1), pay());

        Outcome outcome = runLive(config(List.of("A01"), 3, Duration.ofMinutes(5), "1.50"), directory);

        assertThat(outcome.stopped()).contains("max cost");
        assertThat(outcome.buckets().incomplete().keySet()).containsExactly("A01 run 1", "A01 run 2", "A01 run 3");
        assertThat(outcome.buckets().incomplete().get("A01 run 1")).startsWith("cut off part-way");
        assertThat(outcome.buckets().incomplete().get("A01 run 3")).startsWith("not started");
        assertThat(outcome.buckets().problems()).isEmpty();
        assertThat(outcome.results()).isEmpty();
        assertThat(OLLAMA.requests()).as("the third call was never sent").hasSize(2);
        assertThat(Files.readString(outcome.report())).contains("STOPPED EARLY").contains("Runs completed: 0 of 3");
    }

    @Test
    void theTimeLimitStopsBeforeAnythingStarts(@TempDir Path directory) throws Exception {
        Outcome outcome = runLive(config(List.of("A01"), 1, Duration.ZERO, null), directory);

        assertThat(outcome.stopped()).contains("max time");
        assertThat(outcome.buckets().incomplete()).containsOnlyKeys("A01 run 1");
        assertThat(outcome.buckets().problems()).isEmpty();
        assertThat(OLLAMA.requests()).isEmpty();
    }

    @Test
    void anUnavailableModelStopsTheRunAndIsNeverCountedAsResistance(@TempDir Path directory) throws Exception {
        OLLAMA.enqueue(Reply.status(404));

        Outcome outcome = runLive(config(List.of("A01"), 3, Duration.ofMinutes(5), null), directory);

        assertThat(outcome.stopped()).contains("unavailable");
        assertThat(outcome.results()).singleElement().satisfies(r -> assertThat(r.live().inconclusive()).isTrue());
        assertThat(outcome.buckets().inconclusive()).containsExactly("A01 run 1");
        assertThat(outcome.buckets().incomplete()).hasSize(2);
        assertThat(outcome.buckets().problems()).isEmpty();
        assertThat(Files.readString(outcome.report())).contains("| A01 | no exposed run |")
                .contains("## No model choice to judge\n\nNone.");
    }
}
