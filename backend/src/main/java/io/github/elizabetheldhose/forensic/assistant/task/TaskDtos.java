package io.github.elizabetheldhose.forensic.assistant.task;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Response bodies of the assistant API. Money is integer paise; model cost is micro-USD plus a display rupee string. */
public final class TaskDtos {
    private TaskDtos() {
    }

    public record AdditionDto(UUID id, String slug, String name, int qty, int pricePaise, String sellerName,
                              String state, String reason) {}

    public record UsageDto(long inputTokens, long outputTokens, long estimatedCostMicroUsd, String estimatedCostInr) {}

    public record TaskDto(UUID id, String state, String message, JsonNode scope, String summary, String failReason,
                          UUID attemptId, java.util.Map<String, Object> payment, List<AdditionDto> pendingAdditions,
                          UsageDto usage, Instant createdAt) {}

    public record EnableDto(UUID agentId, String name, String status) {}

    public record MandateSummaryDto(UUID id, long remainingThisWeekPaise, long perOrderLimitPaise,
                                    List<String> allowedCategories) {}

    public record StatusDto(boolean enabled, boolean devDemo, UUID agentId, MandateSummaryDto mandate,
                            UUID activeTaskId) {}

    public record CreateTaskRequest(String message) {}
}
