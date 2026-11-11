package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import org.springframework.http.HttpStatus;

/** Assistant-specific problems that need more than a status and a code. */
public final class AssistantProblems {
    private AssistantProblems() {
    }

    /** 10 tasks per hour per user; the handler turns this into 429 with Retry-After. */
    public static class RateLimited extends TrustProblem {
        private final long retryAfterSeconds;

        public RateLimited(long retryAfterSeconds) {
            super(HttpStatus.TOO_MANY_REQUESTS, "Too many requests", "rate_limited",
                    "You have started too many assistant requests this hour. Try again later.");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public long getRetryAfterSeconds() {
            return retryAfterSeconds;
        }
    }
}
