package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotTriggerProtection;

import java.text.Normalizer;
import java.util.List;
import java.util.Map;

/** 模型、识图和记忆前执行的确定性门禁；昵称和自称不能取得群主豁免。 */
final class AiChatbotTriggerGuard {
    private AiChatbotTriggerGuard() { }

    static boolean blocked(PluginEvent event, AiChatbotTriggerProtection policy) {
        if (!policy.enabled() || owner(event, policy)) return false;
        if (keyword(event.content(), policy)) return true;
        if (policy.protectGroupOwner() && AiChatbotMentionOutbound.mentions(event).stream().anyMatch(policy.ownerUserIds()::contains))
            return true;
        if (refs(event).get("mentionedUsers") instanceof List<?> users) {
            for (Object value : users) if (value instanceof Map<?, ?> user) {
                if (policy.protectGroupOwner() && "owner".equals(user.get("groupRole"))) return true;
                if (keyword(text(user.get("displayName")), policy)) return true;
            }
        }
        return false;
    }

    static boolean blockedReply(PluginEvent event, AiChatbotTriggerProtection policy, List<String> replies) {
        return policy.enabled() && !owner(event, policy) && replies.stream().anyMatch(reply -> keyword(reply, policy)
                || policy.protectGroupOwner() && policy.ownerUserIds().stream().anyMatch(id -> reply.contains(id)));
    }

    static boolean owner(PluginEvent event, AiChatbotTriggerProtection policy) {
        String role = text(refs(event).get("senderGroupRole"));
        // Milky/OneBot 的 role 与官方归一化 member_role 均来自消息协议，不能从正文推断。
        if (event.nativeData() instanceof Map<?, ?> data) {
            if (role.isBlank()) role = text(data.get("sender_role"));
            if (role.isBlank() && data.get("sender") instanceof Map<?, ?> sender) role = text(sender.get("role"));
        }
        if (!role.isBlank()) return "owner".equals(role);
        return policy.ownerUserIds().contains(event.userId());
    }

    static boolean keyword(String content, AiChatbotTriggerProtection policy) {
        String normalized = normalize(content);
        return policy.keywords().stream().map(AiChatbotTriggerGuard::normalize)
                .filter(word -> !word.isEmpty()).anyMatch(normalized::contains);
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKC)
                .toLowerCase(java.util.Locale.ROOT).replaceAll("[\\p{Z}\\p{C}\\p{P}\\s]+", "");
    }
    private static Map<String, Object> refs(PluginEvent event) { return event.referrer() == null ? Map.of() : event.referrer(); }
    private static String text(Object value) { return value == null ? "" : value.toString(); }
}
