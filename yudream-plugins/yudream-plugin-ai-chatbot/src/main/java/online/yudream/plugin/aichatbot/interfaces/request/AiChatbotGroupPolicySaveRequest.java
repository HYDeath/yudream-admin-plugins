package online.yudream.plugin.aichatbot.interfaces.request;

import online.yudream.plugin.aichatbot.application.dto.AiChatbotQuestionPolicy;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotMediaPolicy;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotModelPolicy;

public record AiChatbotGroupPolicySaveRequest(String connectionId, String channelId, boolean enabled, double randomProbability,
                                                int groupContextLimit, int personalContextLimit, int contextExpansionLimit,
                                                int cooldownSeconds, int hourlyReplyLimit, String quietHoursStart,
                                                String quietHoursEnd, String systemPrompt, String persona,
                                                boolean randomToolCallingEnabled, boolean longTermMemoryEnabled, int semanticMemoryTopK,
                                                String agentCode, String providerCode, String modelCode,
                                                String profileProviderCode, String profileModelCode,
                                                Integer profileAnalysisMessageCount,
                                                Integer profileAutoAnalysisIntervalMinutes,
                                                Boolean groupToolOpenAccess,
                                                String mentionReplyInjection, Boolean allowUnboundReplies,
                                                AiChatbotQuestionPolicy questionReply, AiChatbotMediaPolicy media,
                                                online.yudream.plugin.aichatbot.application.dto.AiChatbotConversationPolicy conversation,
                                                Boolean chatEnabled, AiChatbotModelPolicy chatModels,
                                                AiChatbotModelPolicy memoryModels) { }
