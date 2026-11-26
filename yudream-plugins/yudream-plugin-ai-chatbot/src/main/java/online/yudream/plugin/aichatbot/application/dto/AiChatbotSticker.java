package online.yudream.plugin.aichatbot.application.dto;

import java.util.List;

public record AiChatbotSticker(String id, String name, String description, List<String> tags,
        String contentType, int byteSize, int frameCount, String frameCoverage,
        String connectionId, String channelId, String source, boolean enabled, long createdAt,
        String riskLevel, String riskReason) {
    public AiChatbotSticker {
        riskLevel = riskLevel == null ? "" : riskLevel;
        riskReason = riskReason == null ? "" : riskReason;
    }
}
