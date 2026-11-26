package online.yudream.plugin.aichatbot.application.dto;

public record AiChatbotQuestionPolicy(boolean enabled, double probability, int cooldownSeconds) {
    public AiChatbotQuestionPolicy {
        if (!Double.isFinite(probability) || probability < 0 || probability > 1)
            throw new IllegalArgumentException("提问回复概率必须在 0 到 1 之间");
        if (cooldownSeconds < 1 || cooldownSeconds > 3600)
            throw new IllegalArgumentException("提问回复冷却必须在 1 到 3600 秒之间");
    }

    public static AiChatbotQuestionPolicy defaults() { return new AiChatbotQuestionPolicy(false, 1, 90); }
}
