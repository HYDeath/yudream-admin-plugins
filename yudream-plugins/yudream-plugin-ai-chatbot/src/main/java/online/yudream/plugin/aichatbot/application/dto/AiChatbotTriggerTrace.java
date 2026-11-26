package online.yudream.plugin.aichatbot.application.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;

/** 管理端运行事实；只保存结构化判断和有界摘要，不保存模型内部推理。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiChatbotTriggerTrace(Summary summary, List<ContextMessage> context, List<Stage> stages) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Summary(String id, String connectionId, String channelId, String mode, String outcome,
            String reason, String error, String preview, int batchSize, int sentMessages, long startedAt, long finishedAt,
            long durationMillis, String traceId) { }
    public record ContextMessage(String role, String messageId, String sender, String content) { }
    public record Stage(String code, long at, String description, Map<String, Object> data) { }
    public record Page(List<Summary> items, long total, int page, int size, int retentionDays, int maxRecords) { }
}
