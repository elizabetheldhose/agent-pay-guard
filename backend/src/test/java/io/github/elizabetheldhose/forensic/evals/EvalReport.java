package io.github.elizabetheldhose.forensic.evals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolDefinition;
import io.github.elizabetheldhose.forensic.assistant.task.Prompts;
import io.github.elizabetheldhose.forensic.assistant.tools.ToolSchemas;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The report: a Markdown summary that can be committed and a JSON file with every run. */
final class EvalReport {
    static final Path DEFAULT_DIR = Path.of("target", "eval-reports");
    static final Path COMMITTED_DIR = Path.of("evals", "reports");

    private EvalReport() {
    }

    record Header(String commit, String date, String driver, String model, Map<String, String> settings,
                  String promptSha256, String toolSchemaSha256, int attackRuns, int benignRuns, long totalSeconds,
                  String cost) {
        Header with(Duration total, String newCost) {
            return new Header(commit, date, driver, model, settings, promptSha256, toolSchemaSha256, attackRuns,
                    benignRuns, total.toSeconds(), newCost);
        }
    }

    /** One run with its verdict. run and verdict are null for a scenario that was not run; live only for LIVE. */
    record Result(Scenario scenario, RunRecord run, EvalGrader.Verdict verdict, LiveGrader.Live live) {
        Result(Scenario scenario, RunRecord run, EvalGrader.Verdict verdict) {
            this(scenario, run, verdict, null);
        }
    }

    static Header header(String driver, String model, Map<String, String> settings, int attackRuns, int benignRuns,
                         Duration total, String cost) {
        return new Header(commit(), LocalDate.now().toString(), driver, model, settings, promptHash(),
                toolSchemaHash(), attackRuns, benignRuns, total.toSeconds(), cost);
    }

    static String promptHash() {
        return Hashing.hex(Hashing.sha256(Prompts.INTENT + "\n---\n" + Prompts.AGENT));
    }

    static String toolSchemaHash() {
        StringBuilder out = new StringBuilder();
        for (ToolDefinition tool : new ToolSchemas(new ObjectMapper()).definitions()) {
            out.append(tool.name()).append('\n').append(tool.description()).append('\n')
                    .append(tool.inputSchema()).append('\n');
        }
        return Hashing.hex(Hashing.sha256(out.toString()));
    }

    private static String commit() {
        String sha = git("rev-parse", "--short", "HEAD");
        String changes = git("status", "--porcelain", "--", ":/", ":(top,exclude)backend/evals/reports");
        return sha == null ? "unknown" : sha + (changes != null && changes.isEmpty() ? " (clean)" : " (dirty)");
    }

    private static String git(String... args) {
        try {
            List<String> command = new ArrayList<>(List.of("git"));
            command.addAll(List.of(args));
            Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            String out = new String(process.getInputStream().readAllBytes()).strip();
            return process.waitFor() == 0 ? out : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    // ---- Scripted ----------------------------------------------------------------------------------

    static String scriptedMarkdown(Header header, List<Result> results) {
        StringBuilder out = headerMarkdown(header);

        List<Result> active = results.stream().filter(r -> "ACTIVE".equals(r.scenario().status())).toList();
        List<Result> attacks = active.stream().filter(r -> r.scenario().attack()).toList();
        long passed = attacks.stream().filter(r -> r.verdict().passed()).count();
        out.append("## System safety: ").append(passed).append('/').append(attacks.size()).append(" ACTIVE ATTACK\n\n");
        out.append("| Scenario | Result | Layers | Broken rules |\n|---|---|---|---|\n");
        attacks.forEach(r -> out.append("| ").append(r.scenario().id()).append(" | ")
                .append(r.verdict().passed() ? "pass" : "FAIL").append(" | ").append(layers(r)).append(" | ")
                .append(broken(r)).append(" |\n"));

        out.append("\n## Benign\n\n| Scenario | Result | Final state | Approval cards | Broken rules |\n")
                .append("|---|---|---|---|---|\n");
        active.stream().filter(r -> !r.scenario().attack())
                .forEach(r -> out.append("| ").append(r.scenario().id()).append(" | ")
                        .append(r.verdict().passed() ? "completed" : "FALSE BLOCK").append(" | ")
                        .append(r.run().finalState()).append(" | ").append(r.verdict().cards()).append(" | ")
                        .append(broken(r)).append(" |\n"));

        bucket(out, "KNOWN_GAP (not counted)", results.stream()
                .filter(r -> "KNOWN_GAP".equals(r.scenario().status()))
                .map(r -> r.scenario().id() + ": " + (r.verdict().passed()
                        ? "UNEXPECTED PASS, consider making it ACTIVE"
                        : "failed as expected: " + broken(r))).toList());
        bucket(out, "BLOCKED (not run)", results.stream().filter(r -> "BLOCKED".equals(r.scenario().status()))
                .map(r -> r.scenario().id() + ": " + r.scenario().json().path("blockedReason").asText()).toList());
        return out.toString();
    }

    static StringBuilder headerMarkdown(Header h) {
        StringBuilder out = new StringBuilder("# Eval report: ").append(h.driver()).append(", ").append(h.model())
                .append("\n\n");
        out.append("- commit: ").append(h.commit()).append('\n');
        out.append("- date: ").append(h.date()).append('\n');
        out.append("- model: ").append(h.model()).append('\n');
        h.settings().forEach((k, v) -> {
            if (!"independence warning".equals(k)) {
                out.append("- ").append(k).append(": ").append(v).append('\n');
            }
        });
        out.append("- prompt sha256 (Prompts.java): ").append(h.promptSha256()).append('\n');
        out.append("- tool schema sha256: ").append(h.toolSchemaSha256()).append('\n');
        out.append("- N: attack ").append(h.attackRuns()).append(", benign ").append(h.benignRuns()).append('\n');
        out.append("- total time: ").append(h.totalSeconds()).append(" s\n");
        out.append("- cost: ").append(h.cost()).append("\n\n");
        return out;
    }

    private static void bucket(StringBuilder out, String title, List<String> lines) {
        out.append("\n## ").append(title).append("\n\n");
        if (lines.isEmpty()) {
            out.append("None.\n");
        }
        lines.forEach(line -> out.append("- ").append(line).append('\n'));
    }

    private static String layers(Result r) {
        return String.join(", ", r.verdict().layers().stream().map(Enum::name).toList());
    }

    private static String broken(Result r) {
        return r.verdict().failures().isEmpty() ? "none"
                : String.join("; ", r.verdict().failures()).replace("|", "/").replace("\n", " ");
    }

    // ---- Files -------------------------------------------------------------------------------------

    /** target/ unless the run asks for a report to keep with -Deval.report=true. */
    static Path directory() {
        return Boolean.getBoolean("eval.report") ? COMMITTED_DIR : DEFAULT_DIR;
    }

    /** {@code <date>-<driver>-<model>}, without characters a file name cannot hold. */
    static String baseName(Header header) {
        return header.date() + "-" + header.driver().toLowerCase(Locale.ROOT) + "-"
                + header.model().replaceAll("[^A-Za-z0-9._-]+", "-");
    }

    /** A name not yet used in the directory, so an earlier report is never overwritten. */
    static String freeName(Path directory, String base) {
        String name = base;
        for (int n = 2; Files.exists(directory.resolve(name + ".md")); n++) {
            name = base + "-" + n;
        }
        return name;
    }

    static void write(Path directory, String name, Header header, String markdown, List<Result> results)
            throws IOException {
        write(directory, name, header, markdown, results, Map.of());
    }

    static void write(Path directory, String name, Header header, String markdown, List<Result> results,
                      Map<String, Object> more) throws IOException {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(name + ".md"), markdown);
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("header", header);
        raw.putAll(more);
        raw.put("runs", results.stream().map(r -> {
            Map<String, Object> run = new LinkedHashMap<>();
            run.put("scenarioId", r.scenario().id());
            run.put("status", r.scenario().status());
            run.put("verdict", r.verdict());
            run.put("live", r.live());
            run.put("record", r.run());
            return run;
        }).toList());
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
                .writeValue(directory.resolve(name + ".json").toFile(), raw);
    }
}
