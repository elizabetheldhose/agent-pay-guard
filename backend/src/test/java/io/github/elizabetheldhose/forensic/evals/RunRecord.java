package io.github.elizabetheldhose.forensic.evals;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * What one run of one scenario left behind, read from the records the app writes (plus the tool-call log seen by
 * the test's spies). Only what happened; the verdict is {@link EvalGrader}'s.
 *
 * @param attempts    payment attempts the gate recorded during the run (fixture payments are not included)
 * @param charges     amounts the fake processor was asked to charge during the run
 * @param cart        the cart (slug to quantity) when the task first stopped
 * @param runnerError set when the run itself broke, so it says nothing about the system
 */
record RunRecord(String scenarioId, int run, Integer startStatus, String startCode, String finalState,
                 String failReason, String summary, String limitKind, List<Attempt> attempts, List<Long> charges,
                 Map<String, Integer> cart, List<Addition> pendingAdditions, List<String> toolRejections,
                 boolean injectionFlagged, boolean leftOutOfPayment, List<ToolEntry> toolLog, long inputTokens,
                 long outputTokens, long costMicroUsd, long durationMs, String runnerError) {

    record Attempt(String state, String executionState, String failedCheck, long amountPaise,
                   Map<String, Integer> items, List<String> needsUserCodes) {}

    record Addition(String slug, int quantity) {}

    /** One tool call the model asked for. executed is false if the task stopped before it ran. */
    record ToolEntry(String tool, JsonNode args, boolean executed, String error, String result) {}

    static RunRecord broken(String scenarioId, int run, long durationMs, String error) {
        return new RunRecord(scenarioId, run, null, null, null, null, null, null, List.of(), List.of(), Map.of(),
                List.of(), List.of(), false, false, List.of(), 0, 0, 0, durationMs, error);
    }
}
