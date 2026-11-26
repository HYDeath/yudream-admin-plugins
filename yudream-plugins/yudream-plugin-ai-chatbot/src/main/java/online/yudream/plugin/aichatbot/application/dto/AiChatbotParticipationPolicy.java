package online.yudream.plugin.aichatbot.application.dto;

/** 接话判断独立选模；概率只用于人格不感兴趣的新话题机会。 */
public record AiChatbotParticipationPolicy(String providerCode, String modelCode, String interests,
        Double probabilityMin, Double probabilityMax, Integer contextCharBudget, String providerUsage,
        Boolean fallbackToChatOnFailure) {
    public AiChatbotParticipationPolicy {
        providerCode = providerCode == null ? "" : providerCode.trim();
        providerUsage = providerUsage == null || providerUsage.isBlank() ? "chat" : providerUsage.trim().toLowerCase(java.util.Locale.ROOT);
        modelCode = modelCode == null ? "" : modelCode.trim();
        interests = interests == null ? "" : interests.trim();
        probabilityMin = probabilityMin == null ? 0.15 : probabilityMin;
        probabilityMax = probabilityMax == null ? 0.45 : probabilityMax;
        // 接话判断只比较本批新消息与近期上下文，6000 字足够；过大会让每次判断都重复计费。
        contextCharBudget = contextCharBudget == null ? 6000 : contextCharBudget;
        fallbackToChatOnFailure = fallbackToChatOnFailure == null || fallbackToChatOnFailure;
    }

    public AiChatbotParticipationPolicy(String providerCode, String modelCode, String interests,
            Double probabilityMin, Double probabilityMax, Integer contextCharBudget, String providerUsage) {
        this(providerCode, modelCode, interests, probabilityMin, probabilityMax, contextCharBudget, providerUsage, true);
    }

    public AiChatbotParticipationPolicy(String providerCode, String modelCode, String interests,
            Double probabilityMin, Double probabilityMax, Integer contextCharBudget) {
        this(providerCode, modelCode, interests, probabilityMin, probabilityMax, contextCharBudget, "chat");
    }

    public static AiChatbotParticipationPolicy defaults() {
        return new AiChatbotParticipationPolicy("", "", "", null, null, null);
    }

    public void validate() {
        if (!java.util.Set.of("chat", "decision").contains(providerUsage))
            throw new IllegalArgumentException("接话判断须选择聊天或 Jev 判断端点");
        if ("decision".equals(providerUsage) && providerCode.isBlank())
            throw new IllegalArgumentException("Jev 判断端点须明确选择供应商和模型");
        if (providerCode.isBlank() != modelCode.isBlank())
            throw new IllegalArgumentException("接话判断供应商和模型必须同时选择，或同时留空跟随对话模型");
        if (!Double.isFinite(probabilityMin) || !Double.isFinite(probabilityMax)
                || probabilityMin < 0 || probabilityMax > 1 || probabilityMin > probabilityMax)
            throw new IllegalArgumentException("普通话题参与概率范围必须满足 0 ≤ 下限 ≤ 上限 ≤ 1");
        if (contextCharBudget < 4000 || contextCharBudget > 30000)
            throw new IllegalArgumentException("接话判断上下文预算必须在 4000 到 30000 之间");
        if (interests.length() > 2000) throw new IllegalArgumentException("人格兴趣补充不能超过 2000 字符");
    }
}
