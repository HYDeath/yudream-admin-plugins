package online.yudream.plugin.qqbotautomation.application.dto;

import java.util.List;

/** channelId 为空时为连接默认值；群级配置完整覆盖默认值。 */
public record ActivityPolicy(String connectionId, String channelId, boolean enabled, boolean whitelistMode,
                             List<String> whitelistUserIds, String pushTime, String timeZone,
                             double timeoutDays, int retentionDays, String alertTemplate) {
    public static final String DEFAULT_TEMPLATE = "{nickname} 已连续 {days} 天未发言（最后发言：{last_seen}）";

    public ActivityPolicy {
        whitelistUserIds = whitelistUserIds == null ? List.of() : List.copyOf(whitelistUserIds);
    }

    public static ActivityPolicy defaults(String connectionId, String channelId) {
        return new ActivityPolicy(connectionId, channelId, false, false, List.of(), "09:00", "UTC", 1, 90, DEFAULT_TEMPLATE);
    }

    public ActivityPolicy forGroup(String groupId) {
        return new ActivityPolicy(connectionId, groupId, enabled, whitelistMode, whitelistUserIds,
                pushTime, timeZone, timeoutDays, retentionDays, alertTemplate);
    }
}
