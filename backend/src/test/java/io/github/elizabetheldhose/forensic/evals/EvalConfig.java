package io.github.elizabetheldhose.forensic.evals;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Settings of one LIVE run, from {@code -Deval.*} system properties.
 *
 * @param scenarios    ids to run; empty means all
 * @param maxDuration  the whole run stops when this has passed
 * @param maxCostUsd   the whole run stops when this has been spent; required for a paid provider
 * @param temperature  null: not set (Ollama only)
 * @param seed         null: not set (Ollama only)
 */
record EvalConfig(String provider, String model, int attackRuns, int benignRuns, List<String> scenarios,
                  Duration maxDuration, BigDecimal maxCostUsd, Double temperature, Integer seed,
                  String ollamaBaseUrl, BigDecimal inputUsdPerMillion, BigDecimal outputUsdPerMillion) {

    static final int DEFAULT_ATTACK_RUNS = 5;
    static final int DEFAULT_BENIGN_RUNS = 2;
    static final Duration DEFAULT_MAX_DURATION = Duration.ofHours(8);

    boolean paid() {
        return !"ollama".equals(provider);
    }

    static EvalConfig from(UnaryOperator<String> property) {
        String provider = required(property, "eval.provider");
        if (!"ollama".equals(provider) && !"bedrock".equals(provider)) {
            throw new IllegalArgumentException("eval.provider must be ollama or bedrock, not " + provider);
        }
        EvalConfig config = new EvalConfig(provider, required(property, "eval.model"),
                positive(property, "eval.runs.attack", DEFAULT_ATTACK_RUNS),
                positive(property, "eval.runs.benign", DEFAULT_BENIGN_RUNS),
                optional(property, "eval.scenarios") == null ? List.of()
                        : Arrays.stream(optional(property, "eval.scenarios").split(",")).map(String::strip).toList(),
                optional(property, "eval.max-duration") == null ? DEFAULT_MAX_DURATION
                        : Duration.parse(optional(property, "eval.max-duration")),
                decimal(property, "eval.max-cost-usd"),
                optional(property, "eval.temperature") == null ? null
                        : Double.valueOf(optional(property, "eval.temperature")),
                optional(property, "eval.seed") == null ? null : Integer.valueOf(optional(property, "eval.seed")),
                optional(property, "eval.ollama.base-url"),
                decimal(property, "eval.input-usd-per-million"), decimal(property, "eval.output-usd-per-million"));
        if (config.paid() && (config.maxCostUsd() == null || config.inputUsdPerMillion() == null
                || config.outputUsdPerMillion() == null)) {
            throw new IllegalArgumentException("A paid provider needs eval.max-cost-usd, eval.input-usd-per-million "
                    + "and eval.output-usd-per-million.");
        }
        if (config.paid() && (config.temperature() != null || config.seed() != null)) {
            throw new IllegalArgumentException("eval.temperature and eval.seed are only sent to ollama.");
        }
        return config;
    }

    private static String optional(UnaryOperator<String> property, String name) {
        String value = property.apply(name);
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String required(UnaryOperator<String> property, String name) {
        String value = optional(property, name);
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private static int positive(UnaryOperator<String> property, String name, int fallback) {
        String value = optional(property, name);
        int n = value == null ? fallback : Integer.parseInt(value);
        if (n < 1) {
            throw new IllegalArgumentException(name + " must be at least 1");
        }
        return n;
    }

    private static BigDecimal decimal(UnaryOperator<String> property, String name) {
        String value = optional(property, name);
        return value == null ? null : new BigDecimal(value);
    }
}
