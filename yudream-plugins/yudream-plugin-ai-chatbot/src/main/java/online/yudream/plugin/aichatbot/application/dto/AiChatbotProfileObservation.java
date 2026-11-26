package online.yudream.plugin.aichatbot.application.dto;

/** 用户发言证据；messageId 用于跨观察库与消息库去重，历史记录可为空。 */
public record AiChatbotProfileObservation(String content, long occurredAt, String messageId) {
    public AiChatbotProfileObservation { messageId = messageId == null ? "" : messageId; }
    public AiChatbotProfileObservation(String content, long occurredAt) { this(content, occurredAt, ""); }
}
