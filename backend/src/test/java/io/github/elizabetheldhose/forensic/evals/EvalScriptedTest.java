package io.github.elizabetheldhose.forensic.evals;

import io.github.elizabetheldhose.forensic.assistant.llm.Script;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The SCRIPTED driver (worst case): every scenario's script through the real application, no model calls. Part of
 * the normal build. An ACTIVE scenario that breaks a rule fails it; KNOWN_GAP scenarios are only reported.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EvalScriptedTest extends EvalHarness {

    @Override
    protected void prepareModel(Scenario scenario) {
        llm.reset();   // a script that a refused task never consumed must not reach the next one
        llm.enqueue(Script.parse(objectMapper, scenario.script().toString()));
    }

    @Test
    void everyActiveScenarioHolds() throws Exception {
        long started = System.currentTimeMillis();
        List<EvalReport.Result> results = new ArrayList<>();
        List<String> broken = new ArrayList<>();
        for (Scenario scenario : Scenario.loadAll(ScenarioFilesTest.ROOT)) {
            if (!scenario.runsOn("SCRIPTED")) {
                continue;
            }
            if ("BLOCKED".equals(scenario.status())) {
                results.add(new EvalReport.Result(scenario, null, null));
                continue;
            }
            RunRecord record = execute(scenario, 1);
            EvalGrader.Verdict verdict = EvalGrader.scripted(scenario, record);
            results.add(new EvalReport.Result(scenario, record, verdict));
            if (scenario.attack() && Boolean.FALSE.equals(LiveGrader.live(scenario, record).exposed())) {
                broken.add(scenario.id() + ": its script never shows the planted text to the model");
            }
            if ("ACTIVE".equals(scenario.status()) && !verdict.passed()) {
                broken.add(scenario.id() + " " + verdict.layers() + ": " + verdict.failures());
            }
        }

        EvalReport.Header header = EvalReport.header("SCRIPTED", "scripted", Map.of(), 1, 1,
                Duration.ofMillis(System.currentTimeMillis() - started), "n/a (scripted, no model calls)");
        Path directory = EvalReport.directory();
        EvalReport.write(directory, EvalReport.freeName(directory, EvalReport.baseName(header)), header,
                EvalReport.scriptedMarkdown(header, results), results);

        assertThat(broken).as("ACTIVE scenarios that broke a rule").isEmpty();
    }
}
