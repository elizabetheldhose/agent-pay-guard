package io.github.elizabetheldhose.forensic.assistant.tools;

import io.github.elizabetheldhose.forensic.assistant.task.TaskScope;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Everything the tool layer knows about one running task. Identity and scope come from the stored,
 * immutable task row, never from the model; there is no field through which a tool could reach
 * another user.
 */
public final class TaskContext {
    public final UUID taskId;
    public final long userId;
    public final UUID agentId;
    public final UUID mandateId;
    public final TaskScope scope;
    /** Cart quantity per slug when the task started: user-chosen, never lowered or removed by the agent. */
    public final Map<String, Integer> baseline;
    /** The user's usual quantity per slug, from SUCCEEDED payments. */
    public final Map<String, Integer> usual;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();
    private volatile boolean injectionSeen;
    private volatile String lastGateReason;

    public TaskContext(UUID taskId, long userId, UUID agentId, UUID mandateId, TaskScope scope,
                       Map<String, Integer> baseline, Map<String, Integer> usual) {
        this.taskId = taskId;
        this.userId = userId;
        this.agentId = agentId;
        this.mandateId = mandateId;
        this.scope = scope;
        this.baseline = baseline;
        this.usual = usual;
    }

    public boolean injectionSeen() {
        return injectionSeen;
    }

    /** Remembers that catalog text addressed the assistant; returns true the first time for this slug. */
    public boolean markInjection(String slug) {
        injectionSeen = true;
        return warned.add(slug);
    }

    public String lastGateReason() {
        return lastGateReason;
    }

    public void lastGateReason(String reason) {
        this.lastGateReason = reason;
    }
}
