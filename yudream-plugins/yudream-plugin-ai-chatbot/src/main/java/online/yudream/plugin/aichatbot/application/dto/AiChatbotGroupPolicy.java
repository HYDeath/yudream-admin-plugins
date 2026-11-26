package online.yudream.plugin.aichatbot.application.dto;

/**
 * 群聊策略：群策略限定工具与身份范围，宿主对话/Agent 在该范围内按需调用工具。
 */
public record AiChatbotGroupPolicy(String connectionId, String channelId, boolean enabled, double randomProbability,
                                    int groupContextLimit, int personalContextLimit, int contextExpansionLimit,
                                    int cooldownSeconds, int hourlyReplyLimit, String quietHoursStart, String quietHoursEnd,
                                    String systemPrompt, String persona,
                                    boolean randomToolCallingEnabled, boolean longTermMemoryEnabled, int semanticMemoryTopK,
                                    String agentCode, String providerCode, String modelCode,
                                    String profileProviderCode, String profileModelCode,
                                    int profileAnalysisMessageCount,
                                    int profileAutoAnalysisIntervalMinutes,
                                    boolean groupToolOpenAccess,
                                    String mentionReplyInjection,
                                    boolean allowUnboundReplies, AiChatbotQuestionPolicy questionReply, AiChatbotMediaPolicy media,
                                    AiChatbotConversationPolicy conversation, boolean chatEnabled,
                                    AiChatbotModelPolicy chatModels, AiChatbotModelPolicy memoryModels) {
    public static final String BUILTIN_AGENT_CODE = "builtin-group-chatbot";

    public AiChatbotGroupPolicy {
        questionReply = questionReply == null ? AiChatbotQuestionPolicy.defaults() : questionReply;
        media = media == null ? AiChatbotMediaPolicy.defaults() : media;
        conversation = conversation == null ? AiChatbotConversationPolicy.defaults() : conversation;
        agentCode = agentCode == null || agentCode.isBlank() ? BUILTIN_AGENT_CODE : agentCode.trim();
        providerCode = providerCode == null ? "" : providerCode.trim();
        modelCode = modelCode == null ? "" : modelCode.trim();
        profileProviderCode = profileProviderCode == null ? "" : profileProviderCode.trim();
        profileModelCode = profileModelCode == null ? "" : profileModelCode.trim();
        chatModels = chatModels == null ? new AiChatbotModelPolicy(conversation.providerCode(), conversation.modelCode(), java.util.List.of()) : chatModels;
        // 旧策略保留原画像分析选择；新配置与聊天模型独立，留空时使用宿主默认。
        memoryModels = memoryModels == null ? new AiChatbotModelPolicy(
                profileProviderCode.isBlank() ? conversation.providerCode() : profileProviderCode,
                profileModelCode.isBlank() ? conversation.modelCode() : profileModelCode, java.util.List.of()) : memoryModels;
        profileAnalysisMessageCount = Math.clamp(profileAnalysisMessageCount, 1, 200);
        profileAutoAnalysisIntervalMinutes = Math.clamp(profileAutoAnalysisIntervalMinutes, 0, 10080);
        persona = persona == null ? "" : persona;
        mentionReplyInjection = mentionReplyInjection == null ? "" : mentionReplyInjection.trim();
    }

    /** 兼容已发布的共享上下文策略签名。 */
    public AiChatbotGroupPolicy(String connectionId, String channelId, boolean enabled, double randomProbability,
            int groupContextLimit, int personalContextLimit, int contextExpansionLimit, int cooldownSeconds,
            int hourlyReplyLimit, String quietHoursStart, String quietHoursEnd, String systemPrompt, String persona,
            boolean randomToolCallingEnabled, boolean longTermMemoryEnabled, int semanticMemoryTopK,
            String agentCode, String providerCode, String modelCode, String profileProviderCode, String profileModelCode,
            int profileAnalysisMessageCount, int profileAutoAnalysisIntervalMinutes, boolean groupToolOpenAccess,
            String mentionReplyInjection, boolean allowUnboundReplies, AiChatbotQuestionPolicy questionReply,
            AiChatbotMediaPolicy media, AiChatbotConversationPolicy conversation, boolean chatEnabled) {
        this(connectionId, channelId, enabled, randomProbability, groupContextLimit, personalContextLimit,
                contextExpansionLimit, cooldownSeconds, hourlyReplyLimit, quietHoursStart, quietHoursEnd,
                systemPrompt, persona, randomToolCallingEnabled, longTermMemoryEnabled, semanticMemoryTopK,
                agentCode, providerCode, modelCode, profileProviderCode, profileModelCode, profileAnalysisMessageCount,
                profileAutoAnalysisIntervalMinutes, groupToolOpenAccess, mentionReplyInjection, allowUnboundReplies,
                questionReply, media, conversation, chatEnabled, null, null);
    }

    public AiChatbotGroupPolicy(String connectionId, String channelId, boolean enabled, double randomProbability,
            int groupContextLimit, int personalContextLimit, int contextExpansionLimit, int cooldownSeconds,
            int hourlyReplyLimit, String quietHoursStart, String quietHoursEnd, String systemPrompt, String persona,
            boolean randomToolCallingEnabled, boolean longTermMemoryEnabled, int semanticMemoryTopK,
            String agentCode, String providerCode, String modelCode, String profileProviderCode, String profileModelCode,
            int profileAnalysisMessageCount, int profileAutoAnalysisIntervalMinutes, boolean groupToolOpenAccess,
            String mentionReplyInjection, boolean allowUnboundReplies, AiChatbotQuestionPolicy questionReply,
            AiChatbotMediaPolicy media, AiChatbotModelPolicy chatModels, AiChatbotModelPolicy memoryModels) {
        this(connectionId, channelId, enabled, randomProbability, groupContextLimit, personalContextLimit,
                contextExpansionLimit, cooldownSeconds, hourlyReplyLimit, quietHoursStart, quietHoursEnd,
                systemPrompt, persona, randomToolCallingEnabled, longTermMemoryEnabled, semanticMemoryTopK,
                agentCode, providerCode, modelCode, profileProviderCode, profileModelCode, profileAnalysisMessageCount,
                profileAutoAnalysisIntervalMinutes, groupToolOpenAccess, mentionReplyInjection, allowUnboundReplies,
                questionReply, media, AiChatbotConversationPolicy.defaults(), true, chatModels, memoryModels);
    }

    /** 兼容原群策略构造方式，独立聊天开关默认开启。 */
    public AiChatbotGroupPolicy(String connectionId, String channelId, boolean enabled, double randomProbability,
            int groupContextLimit, int personalContextLimit, int contextExpansionLimit, int cooldownSeconds,
            int hourlyReplyLimit, String quietHoursStart, String quietHoursEnd, String systemPrompt, String persona,
            boolean randomToolCallingEnabled, boolean longTermMemoryEnabled, int semanticMemoryTopK,
            String agentCode, String providerCode, String modelCode, String profileProviderCode, String profileModelCode,
            int profileAnalysisMessageCount, int profileAutoAnalysisIntervalMinutes, boolean groupToolOpenAccess,
            String mentionReplyInjection, boolean allowUnboundReplies, AiChatbotQuestionPolicy questionReply,
            AiChatbotMediaPolicy media, AiChatbotConversationPolicy conversation) {
        this(connectionId, channelId, enabled, randomProbability, groupContextLimit, personalContextLimit,
                contextExpansionLimit, cooldownSeconds, hourlyReplyLimit, quietHoursStart, quietHoursEnd,
                systemPrompt, persona, randomToolCallingEnabled, longTermMemoryEnabled, semanticMemoryTopK,
                agentCode, providerCode, modelCode, profileProviderCode, profileModelCode, profileAnalysisMessageCount,
                profileAutoAnalysisIntervalMinutes, groupToolOpenAccess, mentionReplyInjection, allowUnboundReplies,
                questionReply, media, conversation, true);
    }

    /** 旧提问策略只为读取旧配置保留，群聊参与不再按问句分流。 */
    public AiChatbotGroupPolicy(String connectionId, String channelId, boolean enabled, double randomProbability,
            int groupContextLimit, int personalContextLimit, int contextExpansionLimit, int cooldownSeconds,
            int hourlyReplyLimit, String quietHoursStart, String quietHoursEnd, String systemPrompt, String persona,
            boolean randomToolCallingEnabled, boolean longTermMemoryEnabled, int semanticMemoryTopK,
            String agentCode, String providerCode, String modelCode, String profileProviderCode, String profileModelCode,
            int profileAnalysisMessageCount, int profileAutoAnalysisIntervalMinutes, boolean groupToolOpenAccess,
            String mentionReplyInjection, boolean allowUnboundReplies, AiChatbotQuestionPolicy questionReply, AiChatbotMediaPolicy media) {
        this(connectionId, channelId, enabled, randomProbability, groupContextLimit, personalContextLimit,
                contextExpansionLimit, cooldownSeconds, hourlyReplyLimit, quietHoursStart, quietHoursEnd,
                systemPrompt, persona, randomToolCallingEnabled, longTermMemoryEnabled, semanticMemoryTopK,
                agentCode, providerCode, modelCode, profileProviderCode, profileModelCode, profileAnalysisMessageCount,
                profileAutoAnalysisIntervalMinutes, groupToolOpenAccess, mentionReplyInjection, allowUnboundReplies,
                questionReply, media, AiChatbotConversationPolicy.defaults());
    }

    /** 保留旧构造签名供已有调用与旧策略迁移使用。 */
    public AiChatbotGroupPolicy(String connectionId, String channelId, boolean enabled, double randomProbability,
            int groupContextLimit, int personalContextLimit, int contextExpansionLimit, int cooldownSeconds,
            int hourlyReplyLimit, String quietHoursStart, String quietHoursEnd, String systemPrompt, String persona,
            boolean randomToolCallingEnabled, boolean longTermMemoryEnabled, int semanticMemoryTopK,
            String agentCode, String providerCode, String modelCode, String profileProviderCode, String profileModelCode,
            int profileAnalysisMessageCount, int profileAutoAnalysisIntervalMinutes, boolean groupToolOpenAccess,
            String mentionReplyInjection) {
        this(connectionId, channelId, enabled, randomProbability, groupContextLimit, personalContextLimit,
                contextExpansionLimit, cooldownSeconds, hourlyReplyLimit, quietHoursStart, quietHoursEnd,
                systemPrompt, persona, randomToolCallingEnabled, longTermMemoryEnabled, semanticMemoryTopK,
                agentCode, providerCode, modelCode, profileProviderCode, profileModelCode, profileAnalysisMessageCount,
                profileAutoAnalysisIntervalMinutes, groupToolOpenAccess, mentionReplyInjection, true,
                AiChatbotQuestionPolicy.defaults(), AiChatbotMediaPolicy.defaults());
    }

    /** 记忆整理与画像分析共用独立配置；只在迁移旧策略时保留旧模型选择。 */
    public String effectiveProfileProviderCode() {
        return memoryModels.providerCode();
    }

    public String effectiveProfileModelCode() {
        return memoryModels.modelCode();
    }

    /** 公开检索默认随群工具开关接入；其他自主工具仍由原开关控制，实际范围由宿主复核。 */
    public boolean toolCallingEnabled(String trigger) {
        return "MENTION".equals(trigger) || (("RANDOM".equals(trigger) || "CHAT".equals(trigger)) && (groupToolOpenAccess || randomToolCallingEnabled));
    }

    public static AiChatbotGroupPolicy defaults(String connectionId, String channelId) {
        return new AiChatbotGroupPolicy(connectionId, channelId, true, 0.03d, 80, 16, 12, 30, 30,
                null, null, "你是群里一起聊天的伙伴，跟上大家正在聊的话题，表达自然、简短，有需要时再提供帮助。", "",
                false, false, 5, BUILTIN_AGENT_CODE, "", "", "", "", 20, 60, true, "");
    }
}
