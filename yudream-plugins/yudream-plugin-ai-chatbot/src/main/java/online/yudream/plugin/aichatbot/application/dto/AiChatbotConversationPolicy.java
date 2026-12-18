package online.yudream.plugin.aichatbot.application.dto;

/** 群聊参与节奏；模型目录与执行统一由宿主 AI 能力提供。 */
public record AiChatbotConversationPolicy(String mode, int mergeWindowMillis, int maxWaitMillis,
        int decisionIntervalSeconds, int followUpSeconds, int maxReplyMessages,
        int replyIntervalMillis, int contextCharBudget, String providerCode, String modelCode,
        AiChatbotParticipationPolicy participation, AiChatbotTriggerProtection protection, Boolean mentionOnly) {
    public AiChatbotConversationPolicy {
        mode = mode == null || mode.isBlank() ? "MENTION" : mode.trim().toUpperCase(java.util.Locale.ROOT);
        providerCode = providerCode == null ? "" : providerCode.trim();
        modelCode = modelCode == null ? "" : modelCode.trim();
        participation = participation == null ? AiChatbotParticipationPolicy.defaults() : participation;
        protection = protection == null ? AiChatbotTriggerProtection.defaults() : protection;
        // 升级前保存的策略没有该字段，同样按开启处理。
        mentionOnly = mentionOnly == null || mentionOnly;
    }

    public AiChatbotConversationPolicy(String mode, int mergeWindowMillis, int maxWaitMillis,
            int decisionIntervalSeconds, int followUpSeconds, int maxReplyMessages,
            int replyIntervalMillis, int contextCharBudget, String providerCode, String modelCode,
            AiChatbotParticipationPolicy participation, AiChatbotTriggerProtection protection) {
        this(mode, mergeWindowMillis, maxWaitMillis, decisionIntervalSeconds, followUpSeconds, maxReplyMessages,
                replyIntervalMillis, contextCharBudget, providerCode, modelCode, participation, protection, null);
    }

    public AiChatbotConversationPolicy(String mode, int mergeWindowMillis, int maxWaitMillis,
            int decisionIntervalSeconds, int followUpSeconds, int maxReplyMessages,
            int replyIntervalMillis, int contextCharBudget, String providerCode, String modelCode,
            AiChatbotParticipationPolicy participation) {
        this(mode, mergeWindowMillis, maxWaitMillis, decisionIntervalSeconds, followUpSeconds, maxReplyMessages,
                replyIntervalMillis, contextCharBudget, providerCode, modelCode, participation, null);
    }

    /** 保留旧构造与已保存策略；旧评估间隔、连续窗口仅作兼容读取。 */
    public AiChatbotConversationPolicy(String mode, int mergeWindowMillis, int maxWaitMillis,
            int decisionIntervalSeconds, int followUpSeconds, int maxReplyMessages,
            int replyIntervalMillis, int contextCharBudget, String providerCode, String modelCode) {
        this(mode, mergeWindowMillis, maxWaitMillis, decisionIntervalSeconds, followUpSeconds, maxReplyMessages,
                replyIntervalMillis, contextCharBudget, providerCode, modelCode, null);
    }

    /** 「仅 @ 时响应」开启时，已保存的自然/概率参与不生效，但保留原值供关闭开关后恢复。 */
    public String effectiveMode() { return mentionOnly ? "MENTION" : mode; }

    public String decisionProviderCode() { return participation.providerCode().isBlank() ? providerCode : participation.providerCode(); }
    public String decisionModelCode() { return participation.modelCode().isBlank() ? modelCode : participation.modelCode(); }
    public String decisionProviderUsage() { return participation.providerCode().isBlank() ? "chat" : participation.providerUsage(); }

    public static AiChatbotConversationPolicy defaults() {
        return new AiChatbotConversationPolicy("MENTION", 1500, 6000, 12, 90, 3, 1000, 10000, "", "");
    }

    public void validate() {
        participation.validate();
        protection.validate();
        if (!java.util.Set.of("NATURAL", "RANDOM", "MENTION").contains(mode))
            throw new IllegalArgumentException("参与模式必须是 NATURAL、RANDOM 或 MENTION");
        range(mergeWindowMillis, 0, 5000, "消息合并等待");
        range(maxWaitMillis, Math.max(1, mergeWindowMillis), 15000, "最长合并等待");
        range(decisionIntervalSeconds, 1, 300, "参与判断间隔");
        range(followUpSeconds, 0, 600, "连续聊天窗口");
        range(maxReplyMessages, 1, 5, "单轮消息上限");
        range(replyIntervalMillis, 0, 3000, "分条发送间隔");
        range(contextCharBudget, 4000, 60000, "上下文字符预算");
        if (providerCode.isBlank() != modelCode.isBlank())
            throw new IllegalArgumentException("对话供应商和模型必须同时选择，或同时留空使用系统默认");
    }

    private static void range(int value, int min, int max, String name) {
        if (value < min || value > max) throw new IllegalArgumentException(name + "必须在 " + min + " 到 " + max + " 之间");
    }
}
