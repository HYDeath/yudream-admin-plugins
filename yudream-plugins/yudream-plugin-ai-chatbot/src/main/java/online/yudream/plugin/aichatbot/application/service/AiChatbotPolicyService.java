package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotGroupPolicy;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotModelPolicy;

import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class AiChatbotPolicyService {
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    private final PluginDocumentStore documents;
    public AiChatbotPolicyService(PluginDocumentStore documents) { this.documents = documents; }
    public AiChatbotGroupPolicy get(String connectionId, String channelId) {
        requireId(connectionId, "connectionId"); requireId(channelId, "channelId");
        return documents.findById("group-policy", id(connectionId, channelId)).map(this::fromDocument)
                .orElseGet(() -> AiChatbotGroupPolicy.defaults(connectionId, channelId));
    }
    public List<AiChatbotGroupPolicy> list() { return documents.findAll("group-policy", 1, 200).stream().map(this::fromDocument).toList(); }
    public AiChatbotGroupPolicy save(AiChatbotGroupPolicy policy) {
        if (policy == null) throw new IllegalArgumentException("群聊配置不能为空"); validate(policy);
        documents.save("group-policy", id(policy.connectionId(), policy.channelId()), toDocument(policy)); return policy;
    }
    public boolean allowReply(AiChatbotGroupPolicy policy, long now, boolean explicitMention) {
        return replyBlockReason(policy, now, explicitMention).isEmpty();
    }
    public String replyBlockReason(AiChatbotGroupPolicy policy, long now, boolean explicitMention) {
        if (!policy.enabled()) return "GROUP_DISABLED";
        if (!policy.chatEnabled()) return "CHAT_DISABLED";
        if (inQuietHours(policy)) return "QUIET_HOURS";
        Map<String, Object> state = documents.findById("reply-state", id(policy.connectionId(), policy.channelId())).orElse(Map.of());
        long last = longValue(state.get("lastReplyAt"), 0), hour = now / 3_600_000L * 3_600_000L;
        if (!explicitMention && now - last < policy.cooldownSeconds() * 1000L) return "COOLDOWN";
        if (longValue(state.get("hourStart"), -1) == hour && longValue(state.get("replies"), 0) >= policy.hourlyReplyLimit()) return "HOURLY_LIMIT";
        return "";
    }
    public boolean inFollowUp(AiChatbotGroupPolicy policy, long now) {
        long last = documents.findById("reply-state", id(policy.connectionId(), policy.channelId()))
                .map(state -> longValue(state.get("lastReplyAt"), 0)).orElse(0L);
        return policy.conversation().followUpSeconds() > 0 && last > 0 && now >= last && now - last <= policy.conversation().followUpSeconds() * 1000L;
    }
    public boolean allowConversation(AiChatbotGroupPolicy policy, long now, boolean mentioned) {
        // 自然参与由兴趣、实际接续和反馈判断，不能由机器人上次发言时间自行续期。
        return allowReply(policy, now, mentioned);
    }
    public String conversationBlockReason(AiChatbotGroupPolicy policy, long now, boolean mentioned) {
        return replyBlockReason(policy, now, mentioned);
    }
    public void recordReply(AiChatbotGroupPolicy policy, long now) { recordReply(policy, now, "MENTION"); }
    public void recordReply(AiChatbotGroupPolicy policy, long now, String mode) {
        String id = id(policy.connectionId(), policy.channelId()); Map<String, Object> previous = documents.findById("reply-state", id).orElse(Map.of());
        long hour = now / 3_600_000L * 3_600_000L, replies = longValue(previous.get("hourStart"), -1) == hour ? longValue(previous.get("replies"), 0) + 1 : 1;
        documents.save("reply-state", id, Map.of("lastReplyAt", now, "hourStart", hour, "replies", replies));
    }
    private AiChatbotGroupPolicy fromDocument(Map<String, Object> doc) {
        String connectionId = stringValue(doc.get("connectionId")), channelId = stringValue(doc.get("channelId")); AiChatbotGroupPolicy d = AiChatbotGroupPolicy.defaults(connectionId, channelId);
        String prompt = stringValue(doc.get("systemPrompt"));
        return new AiChatbotGroupPolicy(connectionId, channelId, boolValue(doc.get("enabled"), d.enabled()), doubleValue(doc.get("randomProbability"), d.randomProbability()),
                intValue(doc.get("groupContextLimit"), d.groupContextLimit()), intValue(doc.get("personalContextLimit"), d.personalContextLimit()), intValue(doc.get("contextExpansionLimit"), d.contextExpansionLimit()),
                intValue(doc.get("cooldownSeconds"), d.cooldownSeconds()), intValue(doc.get("hourlyReplyLimit"), d.hourlyReplyLimit()), nullable(doc.get("quietHoursStart")), nullable(doc.get("quietHoursEnd")), prompt.isBlank() ? d.systemPrompt() : prompt, stringValue(doc.get("persona")), boolValue(doc.get("randomToolCallingEnabled"), false), boolValue(doc.get("longTermMemoryEnabled"), false), intValue(doc.get("semanticMemoryTopK"), d.semanticMemoryTopK()), stringValue(doc.get("agentCode")), stringValue(doc.get("providerCode")), stringValue(doc.get("modelCode")), stringValue(doc.get("profileProviderCode")), stringValue(doc.get("profileModelCode")), intValue(doc.get("profileAnalysisMessageCount"), d.profileAnalysisMessageCount()), intValue(doc.get("profileAutoAnalysisIntervalMinutes"), d.profileAutoAnalysisIntervalMinutes()), boolValue(doc.get("groupToolOpenAccess"), d.groupToolOpenAccess()), stringValue(doc.get("mentionReplyInjection")), boolValue(doc.get("allowUnboundReplies"), true),
                doc.get("questionReply") == null ? null : JSON.convertValue(doc.get("questionReply"), online.yudream.plugin.aichatbot.application.dto.AiChatbotQuestionPolicy.class),
                doc.get("media") == null ? null : JSON.convertValue(doc.get("media"), online.yudream.plugin.aichatbot.application.dto.AiChatbotMediaPolicy.class),
                doc.get("conversation") == null ? null : JSON.convertValue(doc.get("conversation"), online.yudream.plugin.aichatbot.application.dto.AiChatbotConversationPolicy.class),
                boolValue(doc.get("chatEnabled"), true),
                doc.get("chatModels") == null ? null : JSON.convertValue(doc.get("chatModels"), AiChatbotModelPolicy.class),
                doc.get("memoryModels") == null ? null : JSON.convertValue(doc.get("memoryModels"), AiChatbotModelPolicy.class));
    }
    private Map<String, Object> toDocument(AiChatbotGroupPolicy p) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("connectionId", p.connectionId()); v.put("channelId", p.channelId()); v.put("enabled", p.enabled()); v.put("randomProbability", p.randomProbability());
        v.put("groupContextLimit", p.groupContextLimit()); v.put("personalContextLimit", p.personalContextLimit()); v.put("contextExpansionLimit", p.contextExpansionLimit());
        v.put("cooldownSeconds", p.cooldownSeconds()); v.put("hourlyReplyLimit", p.hourlyReplyLimit());
        if (p.quietHoursStart() != null) v.put("quietHoursStart", p.quietHoursStart());
        if (p.quietHoursEnd() != null) v.put("quietHoursEnd", p.quietHoursEnd());
        v.put("systemPrompt", p.systemPrompt()); v.put("persona", p.persona()); v.put("randomToolCallingEnabled", p.randomToolCallingEnabled()); v.put("longTermMemoryEnabled", p.longTermMemoryEnabled()); v.put("semanticMemoryTopK", p.semanticMemoryTopK()); v.put("agentCode", p.agentCode());
        if (!p.providerCode().isBlank()) v.put("providerCode", p.providerCode());
        if (!p.modelCode().isBlank()) v.put("modelCode", p.modelCode());
        if (!p.profileProviderCode().isBlank()) v.put("profileProviderCode", p.profileProviderCode());
        if (!p.profileModelCode().isBlank()) v.put("profileModelCode", p.profileModelCode());
        v.put("profileAnalysisMessageCount", p.profileAnalysisMessageCount());
        v.put("profileAutoAnalysisIntervalMinutes", p.profileAutoAnalysisIntervalMinutes());
        v.put("groupToolOpenAccess", p.groupToolOpenAccess());
        if (!p.mentionReplyInjection().isBlank()) v.put("mentionReplyInjection", p.mentionReplyInjection());
        v.put("allowUnboundReplies", p.allowUnboundReplies());
        v.put("chatEnabled", p.chatEnabled());
        v.put("questionReply", JSON.convertValue(p.questionReply(), Map.class));
        v.put("media", JSON.convertValue(p.media(), Map.class));
        v.put("conversation", JSON.convertValue(p.conversation(), Map.class));
        v.put("chatModels", JSON.convertValue(p.chatModels(), Map.class));
        v.put("memoryModels", JSON.convertValue(p.memoryModels(), Map.class));
        v.put("updatedAt", System.currentTimeMillis()); return v;
    }
    private void validate(AiChatbotGroupPolicy p) {
        requireId(p.connectionId(), "connectionId"); requireId(p.channelId(), "channelId");
        p.chatModels().validate(); p.memoryModels().validate();
        if (!Double.isFinite(p.randomProbability()) || p.randomProbability() < 0 || p.randomProbability() > 1) throw new IllegalArgumentException("随机回复概率必须在 0 到 1 之间");
        range(p.groupContextLimit(), "群聊上下文条数", 200); range(p.personalContextLimit(), "个人上下文条数", 32); range(p.contextExpansionLimit(), "上下文扩展条数", 32); range(p.cooldownSeconds(), "冷却时间", 3600); range(p.hourlyReplyLimit(), "每小时回复上限", 1000);
        p.conversation().validate();
        time(p.quietHoursStart()); time(p.quietHoursEnd());
    }
    private boolean inQuietHours(AiChatbotGroupPolicy p) { if (p.quietHoursStart() == null || p.quietHoursEnd() == null) return false; LocalTime s = LocalTime.parse(p.quietHoursStart()), e = LocalTime.parse(p.quietHoursEnd()), n = LocalTime.now(); return s.equals(e) || (s.isBefore(e) ? !n.isBefore(s) && n.isBefore(e) : !n.isBefore(s) || n.isBefore(e)); }
    private String id(String connectionId, String channelId) { return connectionId + ":" + channelId; }
    private void requireId(String value, String name) { if (value == null || value.isBlank()) throw new IllegalArgumentException(name + "不能为空"); }
    private void range(int value, String name, int max) { if (value < 1 || value > max) throw new IllegalArgumentException(name + "必须在 1 到 " + max + " 之间"); }
    private void time(String value) { if (value != null) LocalTime.parse(value); }
    private String stringValue(Object value) { return value == null ? "" : String.valueOf(value); }
    private String nullable(Object value) { String v = stringValue(value).trim(); return v.isBlank() ? null : v; }
    private boolean boolValue(Object value, boolean fallback) { return value instanceof Boolean b ? b : fallback; }
    private int intValue(Object value, int fallback) { return value instanceof Number n ? n.intValue() : fallback; }
    private long longValue(Object value, long fallback) { return value instanceof Number n ? n.longValue() : fallback; }
    private double doubleValue(Object value, double fallback) { return value instanceof Number n ? n.doubleValue() : fallback; }
}
