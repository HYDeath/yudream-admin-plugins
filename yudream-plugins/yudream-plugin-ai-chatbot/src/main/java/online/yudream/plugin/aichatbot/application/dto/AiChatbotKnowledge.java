package online.yudream.plugin.aichatbot.application.dto;

import java.util.List;
import online.yudream.base.plugin.spi.system.memory.PluginSemanticMemoryModelOption;

/** 群内自由对象和公共网络知识；对象无需对应站点账号或系统实体。 */
public final class AiChatbotKnowledge {
    private AiChatbotKnowledge() { }

    public record Evidence(String id, String author, String text, String url, long occurredAt) { }
    public record Entry(String id, String connectionId, String channelId, String subject, String kind,
            List<String> aliases, String relation, String content, String relatedSubject, String context,
            String source, List<Evidence> evidence, double confidence, String status, boolean locked,
            long revision, long createdAt, long updatedAt, String updatedBy) { }
    public record Save(String id, String connectionId, String channelId, String subject, String kind,
            List<String> aliases, String relation, String content, String relatedSubject, String context,
            String status, boolean locked, long revision) { }
    public record Page(List<Entry> items, long total) { }
    public record GroupSettings(String connectionId, String channelId, boolean enabled, boolean autoExtract,
            int intervalMinutes, int batchSize, int recallLimit) {
        public static GroupSettings defaults(String connection, String channel) {
            return new GroupSettings(connection, channel, true, true, 10, 40, 8);
        }
    }
    public record TrendSettings(boolean enabled, List<String> sources, int intervalHours, int dailyLimit,
            boolean enrichWeb, String searchEndpoint, String providerCode, String modelCode, AiChatbotModelPolicy models) {
        public TrendSettings {
            models = models == null ? new AiChatbotModelPolicy(providerCode, modelCode, List.of()) : models;
        }
        public TrendSettings(boolean enabled, List<String> sources, int intervalHours, int dailyLimit,
                boolean enrichWeb, String searchEndpoint, String providerCode, String modelCode) {
            this(enabled, sources, intervalHours, dailyLimit, enrichWeb, searchEndpoint, providerCode, modelCode, null);
        }
        public static TrendSettings defaults() {
            return new TrendSettings(true, List.of("weibo", "tieba", "douyin", "bilibili"), 6, 20,
                    true, "", "", "");
        }
    }
    public record Status(boolean running, long lastAttemptAt, long lastSuccessAt, String error,
            long processed, int pending, long dropped, int lastLearned, int consecutiveFailures, long nextRetryAt, int lastRejected) { }
    public record SourceStatus(String source, long lastAttemptAt, long lastSuccessAt, String error, int count) { }
    public record IndexSettings(boolean graphEnabled, boolean vectorEnabled, String providerCode, String modelCode) {
        public static IndexSettings defaults() { return new IndexSettings(true, true, "", ""); }
    }
    public record IndexStatus(boolean running, boolean graphAvailable, boolean vectorAvailable, String graphMessage,
            String vectorMessage, List<PluginSemanticMemoryModelOption> models, int pendingScopes,
            long lastAttemptAt, long lastSuccessAt, String error) { }
}
