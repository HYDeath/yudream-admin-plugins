package online.yudream.plugin.aichatbot.application.dto;

import java.util.List;

/** 群级触发保护；具体人名、别称和成员 ID 只存管理员配置。 */
public record AiChatbotTriggerProtection(boolean enabled, boolean protectGroupOwner,
                                         List<String> ownerUserIds, List<String> keywords) {
    public AiChatbotTriggerProtection {
        ownerUserIds = clean(ownerUserIds);
        keywords = clean(keywords);
    }

    public static AiChatbotTriggerProtection defaults() {
        return new AiChatbotTriggerProtection(false, true, List.of(), List.of());
    }

    public void validate() {
        if (ownerUserIds.size() > 10 || ownerUserIds.stream().anyMatch(id -> !id.matches("[A-Za-z0-9._:-]{1,128}")))
            throw new IllegalArgumentException("群主成员标识最多 10 个，每个须为有效的平台成员 ID");
        if (keywords.size() > 100 || keywords.stream().anyMatch(word -> word.length() > 100))
            throw new IllegalArgumentException("保护关键词最多 100 个，每个不能超过 100 字符");
    }

    private static List<String> clean(List<String> values) {
        return values == null ? List.of() : values.stream().filter(java.util.Objects::nonNull)
                .map(String::strip).filter(s -> !s.isEmpty()).distinct().toList();
    }
}
