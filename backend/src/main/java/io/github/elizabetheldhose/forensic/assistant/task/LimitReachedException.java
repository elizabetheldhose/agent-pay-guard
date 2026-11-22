package io.github.elizabetheldhose.forensic.assistant.task;

/**
 * A safety cap or the daily budget stopped the task. Thrown before the model call (or payment request) that
 * would have gone over, and turned into the STOPPED_LIMIT state by {@link TaskLifecycle#stopLimit}.
 */
public class LimitReachedException extends RuntimeException {
    /** Which limit, and the unit its value and observed number are in. */
    public enum Limit {
        CALLS("calls"), TOKENS("tokens"), TIME("seconds"), PAYMENTS("requests"), DAILY_BUDGET("micro_usd");

        private final String unit;

        Limit(String unit) {
            this.unit = unit;
        }

        public String unit() {
            return unit;
        }
    }

    private final Limit limit;
    private final long limitValue;
    private final long observed;

    public LimitReachedException(Limit limit, long limitValue, long observed) {
        super(limit + " limit reached (" + observed + " of " + limitValue + " " + limit.unit() + ")");
        this.limit = limit;
        this.limitValue = limitValue;
        this.observed = observed;
    }

    public Limit limit() {
        return limit;
    }

    public long limitValue() {
        return limitValue;
    }

    public long observed() {
        return observed;
    }

    /** Written by code (never by the model); follows "I stopped: " in the task summary. */
    public String reason() {
        return switch (limit) {
            case CALLS -> "I reached my limit of " + limitValue + " model steps for one request";
            case TOKENS -> "I reached my limit of " + limitValue + " tokens for one request";
            case TIME -> "this took longer than " + limitValue + " seconds";
            case PAYMENTS -> "only " + limitValue + (limitValue == 1 ? " payment request is" : " payment requests are")
                    + " allowed for one request";
            case DAILY_BUDGET -> "the assistant has reached its daily usage budget";
        };
    }
}
