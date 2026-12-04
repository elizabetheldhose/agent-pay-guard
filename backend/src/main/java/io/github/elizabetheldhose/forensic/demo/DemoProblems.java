package io.github.elizabetheldhose.forensic.demo;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import org.springframework.http.HttpStatus;

/** Problems "Try the demo" can answer with. */
public final class DemoProblems {
    private DemoProblems() {
    }

    /** 429 with Retry-After. */
    public static class RateLimited extends TrustProblem {
        private final long retryAfterSeconds;

        public RateLimited(String detail, long retryAfterSeconds) {
            super(HttpStatus.TOO_MANY_REQUESTS, "Too many requests", "demo_rate_limited", detail);
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public long getRetryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    public static TrustProblem unavailable(String code, String detail) {
        return new TrustProblem(HttpStatus.SERVICE_UNAVAILABLE, "Demo unavailable", code, detail);
    }
}
