package online.yudream.base.plugin.polls.risk;

/**
 * 风控动作。每个动作在设置里对应一组窗口/额度/冷却参数，
 * 插件内统一由 {@link RiskGuard} 判定，不散落到业务代码里。
 */
public record RiskAction(
        String code,
        String label,
        boolean dailyQuotaEnabled,
        int windowSeconds,
        int windowMax,
        int dailyQuota,
        int cooldownSeconds,
        int ipDailyQuota
) {
    public static RiskAction vote(int windowSeconds, int windowMax, int dailyQuota, int cooldownSeconds, int ipDailyQuota) {
        return new RiskAction("vote", "投票", true, windowSeconds, windowMax, dailyQuota, cooldownSeconds, ipDailyQuota);
    }

    public static RiskAction propose(int windowSeconds, int windowMax, int dailyQuota, int cooldownSeconds, int ipDailyQuota) {
        return new RiskAction("propose", "发起提案", true, windowSeconds, windowMax, dailyQuota, cooldownSeconds, ipDailyQuota);
    }

    public boolean usesWindow() {
        return windowSeconds > 0 && windowMax > 0;
    }

    public boolean usesDailyQuota() {
        return dailyQuotaEnabled && dailyQuota > 0;
    }

    public boolean usesCooldown() {
        return cooldownSeconds > 0;
    }

    public boolean usesIpQuota() {
        return ipDailyQuota > 0;
    }
}
