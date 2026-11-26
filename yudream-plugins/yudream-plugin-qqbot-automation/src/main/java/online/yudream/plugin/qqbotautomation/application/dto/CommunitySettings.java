package online.yudream.plugin.qqbotautomation.application.dto;

import java.util.LinkedHashMap;
import java.util.Map;

/** 群级覆盖以整个配置组继承，避免半组阈值组合出意外处置。 */
public record CommunitySettings(boolean reportsEnabled, boolean searchEnabled, int retentionDays,
                                int reportCooldownSeconds, int warningMuteThreshold, long warningMuteSeconds,
                                int warningKickThreshold) {
    public CommunitySettings {
        if (retentionDays < 1 || retentionDays > 90) throw new IllegalArgumentException("消息保留天数必须为 1–90 天");
        if (reportCooldownSeconds < 0 || reportCooldownSeconds > 3600) throw new IllegalArgumentException("举报冷却必须为 0–3600 秒");
        if (warningMuteThreshold < 0 || warningMuteThreshold > 100 || warningKickThreshold < 0 || warningKickThreshold > 100)
            throw new IllegalArgumentException("警告处置阈值必须为 0–100；0 表示关闭");
        if (warningMuteSeconds < 1 || warningMuteSeconds > 2592000) throw new IllegalArgumentException("警告禁言时长必须为 1–2592000 秒");
    }

    public static CommunitySettings defaults() { return new CommunitySettings(false, false, 7, 60, 0, 600, 0); }

    public static CommunitySettings from(Object source) {
        if (!(source instanceof Map<?, ?> m)) return defaults();
        var d = defaults();
        return new CommunitySettings(Boolean.TRUE.equals(m.get("reportsEnabled")), Boolean.TRUE.equals(m.get("searchEnabled")),
                number(m, "retentionDays", d.retentionDays()).intValue(),
                number(m, "reportCooldownSeconds", d.reportCooldownSeconds()).intValue(),
                number(m, "warningMuteThreshold", 0).intValue(), number(m, "warningMuteSeconds", 600).longValue(),
                number(m, "warningKickThreshold", 0).intValue());
    }

    public Map<String, Object> toDocument() {
        var m = new LinkedHashMap<String, Object>();
        m.put("reportsEnabled", reportsEnabled); m.put("searchEnabled", searchEnabled);
        m.put("retentionDays", retentionDays); m.put("reportCooldownSeconds", reportCooldownSeconds);
        m.put("warningMuteThreshold", warningMuteThreshold); m.put("warningMuteSeconds", warningMuteSeconds);
        m.put("warningKickThreshold", warningKickThreshold);
        return m;
    }

    private static Number number(Map<?, ?> m, String key, Number fallback) {
        Object value = m.get(key);
        if (value == null) return fallback;
        try { return Long.parseLong(value.toString()); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("配置 " + key + " 必须为整数"); }
    }
}
