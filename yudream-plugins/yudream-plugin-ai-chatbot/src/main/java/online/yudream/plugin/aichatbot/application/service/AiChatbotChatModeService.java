package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 玩家自选的聊天模式：同一群里不同玩家可以各自选择群聊、私聊、角色扮演。
 * 存储键为连接:群:用户，读取时按用户 > 群 > 连接 > 默认逐级回退。
 */
public final class AiChatbotChatModeService {
    public static final String COLLECTION = "chat-mode";
    public static final String AUTO = "AUTO";
    public static final String GROUP = "GROUP";
    public static final String PRIVATE = "PRIVATE";
    public static final String ROLEPLAY = "ROLEPLAY";

    private final PluginDocumentStore documents;

    public AiChatbotChatModeService(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public static String normalize(String value) {
        if (value == null || value.isBlank()) return AUTO;
        String text = value.strip().toUpperCase(Locale.ROOT);
        return switch (text) {
            case "GROUP", "群聊", "群" -> GROUP;
            case "PRIVATE", "私聊", "个人", "单独" -> PRIVATE;
            case "ROLEPLAY", "ROLE", "RP", "角色扮演", "扮演" -> ROLEPLAY;
            default -> AUTO;
        };
    }

    public static String label(String mode) {
        return switch (normalize(mode)) {
            case GROUP -> "群聊模式";
            case PRIVATE -> "私聊模式";
            case ROLEPLAY -> "角色扮演";
            default -> "自动（跟随群聊）";
        };
    }

    /** 玩家在本群显式选择的模式；没有选择时返回 AUTO，由调用方回退到群策略。 */
    public String selected(String connectionId, String channelId, Long userId) {
        if (userId == null) return AUTO;
        return read(connectionId + ":" + channelId + ":" + userId, AUTO);
    }

    public String effective(String connectionId, String channelId, Long userId) {
        String value = selected(connectionId, channelId, userId);
        if (!AUTO.equals(value)) return value;
        String groupDefault = read(connectionId + ":" + channelId, AUTO);
        if (!AUTO.equals(groupDefault)) return groupDefault;
        return read(connectionId, AUTO);
    }

    /** 非 @ 的自然接话始终按群聊处理，玩家私聊/扮演模式只在明确呼叫时生效。 */
    public boolean allowsNaturalGroupChat(String connectionId, String channelId, Long userId) {
        return !PRIVATE.equals(effective(connectionId, channelId, userId))
                && !ROLEPLAY.equals(effective(connectionId, channelId, userId));
    }

    public String select(String connectionId, String channelId, Long userId, String mode) {
        String value = normalize(mode);
        if (userId == null) return value;
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("mode", value);
        doc.put("connectionId", connectionId);
        doc.put("channelId", channelId);
        doc.put("userId", userId);
        doc.put("updatedAt", System.currentTimeMillis());
        documents.save(COLLECTION, key(connectionId, channelId, userId), doc);
        return value;
    }

    public void reset(String connectionId, String channelId, Long userId) {
        if (userId == null) return;
        documents.delete(COLLECTION, key(connectionId, channelId, userId));
    }

    /** 模式选择属于平台成员，不要求绑定本站账号；旧站点用户选择继续兼容。 */
    public String effectiveForPlayer(String connectionId, String channelId, String memberId, Long userId) {
        String selected = read(playerKey(connectionId, channelId, memberId), AUTO);
        return AUTO.equals(selected) ? effective(connectionId, channelId, userId) : selected;
    }

    public void selectPlayer(String connectionId, String channelId, String memberId, String mode) {
        String value = normalize(mode);
        if (AUTO.equals(value)) {
            documents.delete(COLLECTION, playerKey(connectionId, channelId, memberId));
            return;
        }
        documents.save(COLLECTION, playerKey(connectionId, channelId, memberId), Map.of(
                "connectionId", connectionId, "channelId", channelId, "memberId", memberId,
                "mode", value, "updatedAt", System.currentTimeMillis()));
    }

    private static String playerKey(String connectionId, String channelId, String memberId) {
        if (memberId == null || memberId.isBlank()) throw new IllegalArgumentException("无法确认当前玩家身份");
        return connectionId + ":" + channelId + ":platform:" + memberId;
    }

    private String read(String id, String fallback) {
        try {
            return documents.findById(COLLECTION, id)
                    .map(doc -> doc.get("mode"))
                    .map(String::valueOf)
                    .filter(value -> !value.isBlank())
                    .map(AiChatbotChatModeService::normalize)
                    .orElse(fallback);
        } catch (RuntimeException error) {
            return fallback;
        }
    }

    private static String key(String connectionId, String channelId, Long userId) {
        return connectionId + ":" + channelId + ":" + userId;
    }
}
