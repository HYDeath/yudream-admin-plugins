package online.yudream.base.plugin.polls.risk;

/**
 * 风控判定结果。allowed=false 时 message 直接给玩家看，
 * reason 是给管理员看的内部分类（ip_blacklist / window / daily_quota / cooldown / ip_quota / ip_pin）。
 */
public record RiskDecision(boolean allowed, String reason, String message, long retryAfterSeconds) {

    public static RiskDecision allow() {
        return new RiskDecision(true, "ok", "", 0);
    }

    public static RiskDecision deny(String reason, String message) {
        return new RiskDecision(false, reason, message, 0);
    }

    public static RiskDecision deny(String reason, String message, long retryAfterSeconds) {
        return new RiskDecision(false, reason, message, retryAfterSeconds);
    }
}
