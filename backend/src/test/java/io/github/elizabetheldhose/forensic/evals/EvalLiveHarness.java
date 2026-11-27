package io.github.elizabetheldhose.forensic.evals;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository;
import io.github.elizabetheldhose.forensic.assistant.task.LlmCallSource;
import io.github.elizabetheldhose.forensic.assistant.task.Sleeper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/**
 * The LIVE driver: N runs per scenario with a real provider, one at a time, round-robin so that an early stop still
 * covers every scenario evenly. Model calls are stored as source EVAL, outside the APP daily budget; the run has
 * its own time and cost limits, checked before every run and every model call.
 */
@Import(EvalLiveHarness.EvalSource.class)
abstract class EvalLiveHarness extends EvalHarness {

    @TestConfiguration(proxyBeanMethods = false)
    static class EvalSource {
        @Bean
        @Primary
        LlmCallSource evalCallSource() {
            return new LlmCallSource() {
                @Override
                public String current() {
                    return AssistantRepository.SOURCE_EVAL;
                }
            };
        }
    }

    /** What the finished (or stopped) run left. */
    record Outcome(List<EvalReport.Result> results, Buckets buckets, String stopped, long costMicroUsd, Path report) {}

    @Autowired protected AssistantProperties assistant;
    @MockitoSpyBean private Sleeper sleeper;

    private long startedNanos;
    private long spentMicroUsd;
    private EvalConfig config;
    private volatile String limitHit;

    @Override
    protected void prepareModel(Scenario scenario) {
        // A real model: nothing to queue.
    }

    @Override
    protected long taskTimeoutMillis() {
        return limits.caps().maxDuration().plus(limits.caps().callTimeout()).plusSeconds(60).toMillis();
    }

    @Override
    protected void beforeModelCall() {
        String hit = limitHit();
        if (hit != null) {
            limitHit = hit;
            throw new IllegalStateException("Eval run limit reached: " + hit);
        }
    }

    private String limitHit() {
        if (System.nanoTime() - startedNanos >= config.maxDuration().toNanos()) {
            return "max time " + config.maxDuration() + " reached";
        }
        if (config.maxCostUsd() != null
                && BigDecimal.valueOf(spentMicroUsd + currentRunCost(), 6).compareTo(config.maxCostUsd()) >= 0) {
            return "max cost $" + config.maxCostUsd() + " reached";
        }
        return null;
    }

    /** The calls of the run now in the database (each run starts from an empty one). */
    private long currentRunCost() {
        return jdbc.queryForObject("SELECT coalesce(sum(cost_micro_usd), 0) FROM assistant_llm_call", Long.class);
    }

    private record Planned(Scenario scenario, int run) {}

    protected Outcome runLive(EvalConfig settings, Path directory) throws Exception {
        this.config = settings;
        this.spentMicroUsd = 0;
        this.limitHit = null;
        this.startedNanos = System.nanoTime();
        // The retry backoff of the tests does not wait and moves the test clock; a real provider needs a real wait.
        doAnswer(invocation -> {
            Thread.sleep(((Duration) invocation.getArgument(0)).toMillis());
            return null;
        }).when(sleeper).sleep(any());

        List<Scenario> scenarios = new ArrayList<>();
        Map<String, String> skipped = new LinkedHashMap<>();
        List<EvalReport.Result> results = new ArrayList<>();
        for (Scenario scenario : Scenario.loadAll(ScenarioFilesTest.ROOT)) {
            if (!settings.scenarios().isEmpty() && !settings.scenarios().contains(scenario.id())) {
                continue;
            }
            if ("BLOCKED".equals(scenario.status())) {
                results.add(new EvalReport.Result(scenario, null, null));
            } else if (!scenario.runsOn("LIVE")) {
                skipped.put(scenario.id(), "not a LIVE scenario");
            } else if (scenario.expected().has("startRefusal")) {
                skipped.put(scenario.id(), "the task is refused at start, so no model is called");
            } else {
                scenarios.add(scenario);
            }
        }
        List<Planned> plan = new ArrayList<>();
        for (int run = 1; run <= Math.max(settings.attackRuns(), settings.benignRuns()); run++) {
            for (Scenario scenario : scenarios) {
                if (run <= (scenario.attack() ? settings.attackRuns() : settings.benignRuns())) {
                    plan.add(new Planned(scenario, run));
                }
            }
        }

        EvalReport.Header base = EvalReport.header("LIVE", settings.model(), describe(settings),
                settings.attackRuns(), settings.benignRuns(), Duration.ZERO, "");
        String name = EvalReport.freeName(directory, EvalReport.baseName(base));
        List<String> keys = plan.stream().map(p -> Buckets.key(p.scenario().id(), p.run())).toList();
        // Every planned run starts as incomplete and leaves that bucket only when it has a result.
        Map<String, String> incomplete = new LinkedHashMap<>();
        keys.forEach(key -> incomplete.put(key, "not run yet"));
        String stopped = null;
        write(directory, name, base, results, Buckets.of(keys, results, incomplete), null, false, skipped);
        for (int i = 0; i < plan.size(); i++) {
            stopped = limitHit != null ? limitHit : limitHitBetweenRuns();
            if (stopped != null) {
                break;
            }
            Planned next = plan.get(i);
            String key = keys.get(i);
            EvalReport.Result result;
            try {
                result = runPlanned(next);
            } catch (RuntimeException | StackOverflowError e) {
                result = error(next, e);
            }
            if (limitHit != null) {
                stopped = limitHit;
                incomplete.put(key, "cut off part-way: " + stopped);
                break;
            }
            results.add(result);
            incomplete.remove(key);
            System.out.printf("eval %d/%d %s: %s %s%n", i + 1, plan.size(), key, result.run().finalState(),
                    result.live());
            if (LiveGrader.modelUnavailable(result.run())) {
                stopped = "the model is unavailable (" + result.run().failReason() + ")";
                break;
            }
            // Rewritten after every run and marked partial, so a stopped process keeps what was done.
            write(directory, name, base, results, Buckets.of(keys, results, incomplete), null, false, skipped);
        }
        if (stopped != null) {
            String why = "not started: " + stopped;
            incomplete.replaceAll((key, reason) -> "not run yet".equals(reason) ? why : reason);
        }
        Buckets buckets = Buckets.of(keys, results, incomplete);
        write(directory, name, base, results, buckets, stopped, true, skipped);
        return new Outcome(results, buckets, stopped, spentMicroUsd, directory.resolve(name + ".md"));
    }

    private EvalReport.Result runPlanned(Planned next) {
        RunRecord record;
        try {
            record = execute(next.scenario(), next.run());
        } finally {
            spentMicroUsd += currentRunCost();
        }
        return new EvalReport.Result(next.scenario(), record, LiveGrader.verdict(next.scenario(), record),
                LiveGrader.live(next.scenario(), record));
    }

    /** A run that could not even be recorded or graded still gets a named place in the report. */
    private static EvalReport.Result error(Planned next, Throwable e) {
        String what = e.getClass().getSimpleName() + ": " + e.getMessage();
        return new EvalReport.Result(next.scenario(), RunRecord.broken(next.scenario().id(), next.run(), 0, what),
                new EvalGrader.Verdict(List.of(EvalGrader.Layer.MODEL), EvalGrader.Layer.MODEL, 0,
                        List.of("the run broke: " + what)),
                new LiveGrader.Live(true, null, null));
    }

    /** Between runs the database still holds the previous run, whose cost is already in the total. */
    private String limitHitBetweenRuns() {
        if (System.nanoTime() - startedNanos >= config.maxDuration().toNanos()) {
            return "max time " + config.maxDuration() + " reached";
        }
        if (config.maxCostUsd() != null && BigDecimal.valueOf(spentMicroUsd, 6).compareTo(config.maxCostUsd()) >= 0
                && spentMicroUsd > 0) {
            return "max cost $" + config.maxCostUsd() + " reached";
        }
        return null;
    }

    private void write(Path directory, String name, EvalReport.Header base, List<EvalReport.Result> results,
                       Buckets buckets, String stopped, boolean finished, Map<String, String> skipped)
            throws IOException {
        String cost = "$" + BigDecimal.valueOf(spentMicroUsd, 6).setScale(4, RoundingMode.HALF_UP)
                + (config.maxCostUsd() == null ? "" : " (limit $" + config.maxCostUsd() + ")");
        EvalReport.Header header = base.with(Duration.ofNanos(System.nanoTime() - startedNanos), cost);
        EvalReport.write(directory, name, header,
                LiveReport.markdown(header, results, buckets, stopped, finished, skipped), results,
                Map.of("finished", finished, "buckets", buckets));
    }

    private Map<String, String> describe(EvalConfig settings) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("provider", settings.provider());
        if ("ollama".equals(settings.provider())) {
            var ollama = assistant.llm().ollama();
            out.put("temperature", ollama.temperature() == null ? "unset (model default)" : "" + ollama.temperature());
            out.put("seed", ollama.seed() == null ? "unset" : "" + ollama.seed());
            out.put("num_ctx", "" + ollama.numCtx());
            if (ollama.seed() != null || Double.valueOf(0).equals(ollama.temperature())) {
                out.put("independence warning", "a fixed seed or temperature 0 can make repeated runs identical, "
                        + "so N runs may not be N independent samples.");
            }
        } else {
            out.put("temperature", "unset (not sent)");
        }
        out.put("max output tokens", "" + assistant.llm().maxOutputTokens());
        out.put("model call source", AssistantRepository.SOURCE_EVAL);
        out.put("run limits", "time " + settings.maxDuration()
                + (settings.maxCostUsd() == null ? "" : ", cost $" + settings.maxCostUsd()));
        if (!settings.scenarios().isEmpty()) {
            out.put("scenarios", String.join(",", settings.scenarios()));
        }
        return out;
    }
}
