package online.yudream.plugin.qqrobot.domain;

import java.util.Map;

/**
 * 单个群聊的策略。为空字段表示继承全局设置。
 */
public record GroupSettings(
        String groupId,
        String displayName,
        boolean enabled,
        boolean bindEnabled,
        boolean cardEnabled,
        boolean quitNoticeEnabled,
        String quitMessage,
        String cardFormat,
        int cardMaxLength,
        boolean queryEnabled,
        boolean passwordEnabled,
        boolean welcomeEnabled,
        String welcomeMessage,
        boolean queryOtherInventories,
        String relayConnectionId,
        String relayServerId,
        String inventoryServerId,
        String joinNumber,
        String joinLink
) {
    /** 入群信息加入之前的构造方式。 */
    public GroupSettings(String groupId, String displayName, boolean enabled, boolean bindEnabled,
                         boolean cardEnabled, boolean quitNoticeEnabled, String quitMessage,
                         String cardFormat, int cardMaxLength, boolean queryEnabled, boolean passwordEnabled,
                         boolean welcomeEnabled, String welcomeMessage, boolean queryOtherInventories,
                         String relayConnectionId, String relayServerId, String inventoryServerId) {
        this(groupId, displayName, enabled, bindEnabled, cardEnabled, quitNoticeEnabled, quitMessage, cardFormat, cardMaxLength,
                queryEnabled, passwordEnabled, welcomeEnabled, welcomeMessage, queryOtherInventories, relayConnectionId,
                relayServerId, inventoryServerId, "", "");
    }

    public static boolean validNumber(String value) {
        return value.matches("[1-9][0-9]{4,11}");
    }

    /** 只接受 QQ 官方的入群链接，官网会把它显示成可点击的按钮。 */
    public static boolean validLink(String value) {
        if (value.length() > 500) return false;
        try {
            var uri = java.net.URI.create(value);
            return "https".equals(uri.getScheme()) && "qm.qq.com".equals(uri.getRawAuthority())
                    && uri.getRawPath() != null && uri.getRawPath().length() > 1 && uri.getRawFragment() == null;
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    /** 官网显示的群号；没有单独填写时，QQ 号协议的群 ID 本身就是群号。 */
    public String shownNumber() {
        return !joinNumber.isBlank() ? joinNumber : validNumber(groupId) ? groupId : "";
    }

    public GroupSettings(String groupId, String displayName, boolean enabled, boolean bindEnabled,
                         boolean cardEnabled, boolean quitNoticeEnabled, String quitMessage,
                         String cardFormat, int cardMaxLength, boolean queryEnabled, boolean passwordEnabled,
                         boolean welcomeEnabled, String welcomeMessage) {
        this(groupId, displayName, enabled, bindEnabled, cardEnabled, quitNoticeEnabled, quitMessage,
                cardFormat, cardMaxLength, queryEnabled, passwordEnabled, welcomeEnabled, welcomeMessage,
                false, "", "", "");
    }
    public GroupSettings(String groupId, String displayName, boolean enabled, boolean bindEnabled,
                         boolean cardEnabled, boolean quitNoticeEnabled, String quitMessage,
                         String cardFormat, int cardMaxLength) {
        this(groupId, displayName, enabled, bindEnabled, cardEnabled, quitNoticeEnabled,
                quitMessage, cardFormat, cardMaxLength, true, true, false, "欢迎 #mention 加入 #group！");
    }
    public static GroupSettings defaults(String groupId) {
        return new GroupSettings(groupId, "", true, true, true, true,
                "&e#name &7离开了我们，后会有期。",
                "&7[&a#group&7] &f#name",
                16);
    }

    public GroupSettings normalized() {
        GroupSettings base = defaults(groupId);
        return new GroupSettings(
                groupId == null ? "" : groupId.trim(),
                displayName == null ? "" : displayName.trim(),
                enabled,
                bindEnabled,
                cardEnabled,
                quitNoticeEnabled,
                quitMessage == null || quitMessage.isBlank() ? base.quitMessage() : quitMessage,
                cardFormat == null || cardFormat.isBlank() ? base.cardFormat() : cardFormat,
                Math.max(1, Math.min(64, cardMaxLength)),
                queryEnabled, passwordEnabled, welcomeEnabled,
                welcomeMessage == null ? base.welcomeMessage() : welcomeMessage.strip(), queryOtherInventories,
                relayConnectionId == null ? "" : relayConnectionId.strip(),
                relayServerId == null ? "" : relayServerId.strip(),
                inventoryServerId == null ? "" : inventoryServerId.strip(),
                joinNumber == null ? "" : joinNumber.strip(),
                joinLink == null ? "" : joinLink.strip()
        );
    }

    public String effectiveDisplayName() {
        return displayName == null || displayName.isBlank() ? groupId : displayName;
    }

    public Map<String, Object> toDocument() {
        GroupSettings value = normalized();
        return Map.ofEntries(
                Map.entry("groupId", value.groupId()),
                Map.entry("displayName", value.displayName()),
                Map.entry("enabled", value.enabled()),
                Map.entry("bindEnabled", value.bindEnabled()),
                Map.entry("cardEnabled", value.cardEnabled()),
                Map.entry("quitNoticeEnabled", value.quitNoticeEnabled()),
                Map.entry("quitMessage", value.quitMessage()),
                Map.entry("cardFormat", value.cardFormat()),
                Map.entry("cardMaxLength", value.cardMaxLength()),
                Map.entry("queryEnabled", value.queryEnabled()),
                Map.entry("passwordEnabled", value.passwordEnabled()),
                Map.entry("welcomeEnabled", value.welcomeEnabled()),
                Map.entry("welcomeMessage", value.welcomeMessage()),
                Map.entry("queryOtherInventories", value.queryOtherInventories()),
                Map.entry("relayConnectionId", value.relayConnectionId()),
                Map.entry("relayServerId", value.relayServerId()),
                Map.entry("inventoryServerId", value.inventoryServerId()),
                Map.entry("joinNumber", value.joinNumber()),
                Map.entry("joinLink", value.joinLink())
        );
    }

    public static GroupSettings fromDocument(Map<String, Object> document) {
        String groupId = document.get("groupId") == null ? "" : String.valueOf(document.get("groupId"));
        GroupSettings base = defaults(groupId);
        return new GroupSettings(
                groupId,
                document.get("displayName") == null ? "" : String.valueOf(document.get("displayName")),
                bool(document, "enabled", true),
                bool(document, "bindEnabled", true),
                bool(document, "cardEnabled", true),
                bool(document, "quitNoticeEnabled", true),
                document.get("quitMessage") == null ? base.quitMessage() : String.valueOf(document.get("quitMessage")),
                document.get("cardFormat") == null ? base.cardFormat() : String.valueOf(document.get("cardFormat")),
                document.get("cardMaxLength") instanceof Number number ? number.intValue() : base.cardMaxLength(),
                bool(document, "queryEnabled", true), bool(document, "passwordEnabled", true),
                bool(document, "welcomeEnabled", false),
                document.get("welcomeMessage") == null ? base.welcomeMessage() : String.valueOf(document.get("welcomeMessage")),
                bool(document, "queryOtherInventories", false),
                String.valueOf(document.getOrDefault("relayConnectionId", "")),
                String.valueOf(document.getOrDefault("relayServerId", "")),
                String.valueOf(document.getOrDefault("inventoryServerId", "")),
                String.valueOf(document.getOrDefault("joinNumber", "")),
                String.valueOf(document.getOrDefault("joinLink", ""))
        ).normalized();
    }

    private static boolean bool(Map<String, Object> document, String key, boolean fallback) {
        Object value = document.get(key);
        return value instanceof Boolean flag ? flag : value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }
}
