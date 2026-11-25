package online.yudream.base.plugin.polls.application;

/** 风控拒绝：业务层抛出，HTTP 层映射为 429。 */
public final class RiskRejectedException extends RuntimeException {
    private final String reason;
    private final long retryAfterSeconds;

    public RiskRejectedException(String reason, String message, long retryAfterSeconds) {
        super(message);
        this.reason = reason;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public RiskRejectedException(online.yudream.base.plugin.polls.risk.RiskDecision decision) {
        this(decision.reason(), decision.message(), decision.retryAfterSeconds());
    }

    public String reason() {
        return reason;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
