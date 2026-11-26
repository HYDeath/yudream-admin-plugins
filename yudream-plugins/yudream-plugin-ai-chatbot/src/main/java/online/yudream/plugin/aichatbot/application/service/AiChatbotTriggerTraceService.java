package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatMessage;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotTriggerTrace;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotTriggerTrace.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** 一轮合并消息一条记录；摘要与详情分开存储，列表不会扫描上下文与工具详情。 */
public final class AiChatbotTriggerTraceService implements AutoCloseable {
    public static final String SUMMARIES = "trigger-traces", DETAILS = "trigger-trace-details";
    public static final int RETENTION_DAYS = 7, MAX_RECORDS = 2000;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Logger LOG = Logger.getLogger(AiChatbotTriggerTraceService.class.getName());
    private final PluginDocumentStore documents;
    private final LongSupplier clock;
    private int writes;
    private long warnedAt;
    private boolean closed;
    private final Map<String, Recorder> running = new LinkedHashMap<>();

    public AiChatbotTriggerTraceService(PluginDocumentStore documents) { this(documents, System::currentTimeMillis); }
    AiChatbotTriggerTraceService(PluginDocumentStore documents, LongSupplier clock) { this.documents = documents; this.clock = clock; }

    Recorder begin(String connection, String group, String mode, int batchSize, String preview, boolean persistent) {
        if (!persistent) return noop(); // 沙箱沿用宿主会话诊断，不污染生产记录。
        var recorder = new Recorder(this, UUID.randomUUID().toString(), connection, group, mode, batchSize, preview, clock.getAsLong());
        synchronized (this) { if (closed) return noop(); running.put(recorder.id, recorder); }
        recorder.event("received", "已收到本轮群聊消息", Map.of("batchSize", batchSize));
        return recorder;
    }
    static Recorder noop() { return new Recorder(null, "", "", "", "", 0, "", 0); }
    @Override public void close() {
        List<Recorder> pending;
        synchronized (this) { closed = true; pending = List.copyOf(running.values()); }
        // 不持有存储锁再取得轮次锁，避免与异步阶段回调形成反向锁顺序。
        pending.forEach(Recorder::cancel);
    }

    public Page page(String connection, String group, String mode, String outcome, String query,
            Long from, Long to, int page, int size) {
        if (from != null && to != null && from > to) throw new IllegalArgumentException("开始时间不能晚于结束时间");
        int safePage = Math.max(1, page), safeSize = Math.clamp(size, 1, 100);
        long cutoff = clock.getAsLong() - RETENTION_DAYS * 86_400_000L;
        String term = text(query, 200).toLowerCase(java.util.Locale.ROOT);
        var matched = summaries().stream().filter(row -> row.startedAt() >= cutoff)
                .filter(row -> matches(connection, row.connectionId()) && matches(group, row.channelId())
                        && matches(mode, row.mode()) && matches(outcome, row.outcome()))
                .filter(row -> (from == null || row.startedAt() >= from) && (to == null || row.startedAt() <= to))
                .filter(row -> term.isBlank() || (row.id() + " " + row.traceId() + " " + row.preview() + " " + row.reason()).toLowerCase(java.util.Locale.ROOT).contains(term))
                .sorted(Comparator.comparingLong(Summary::startedAt).reversed().thenComparing(Summary::id))
                .toList();
        long start = (long) (safePage - 1) * safeSize;
        return new Page(start >= matched.size() ? List.of() : matched.subList((int) start, (int) Math.min(matched.size(), start + safeSize)),
                matched.size(), safePage, safeSize, RETENTION_DAYS, MAX_RECORDS);
    }

    public AiChatbotTriggerTrace detail(String id) {
        if (id == null || id.isBlank() || id.length() > 100) throw new IllegalArgumentException("触发记录标识无效");
        var summary = documents.findById(SUMMARIES, id).map(row -> JSON.convertValue(row, Summary.class))
                .filter(row -> row.startedAt() >= clock.getAsLong() - RETENTION_DAYS * 86_400_000L)
                .orElseThrow(() -> new IllegalArgumentException("触发记录不存在或已过期"));
        var stored = documents.findById(DETAILS, id).map(row -> JSON.convertValue(row, AiChatbotTriggerTrace.class));
        return stored.map(row -> new AiChatbotTriggerTrace(summary, row.context(), row.stages()))
                .orElseGet(() -> new AiChatbotTriggerTrace(summary, List.of(), List.of()));
    }

    public synchronized void prune() {
        try {
            var rows = summaries().stream().sorted(Comparator.comparingLong(Summary::startedAt).reversed().thenComparing(Summary::id)).toList();
            long cutoff = clock.getAsLong() - RETENTION_DAYS * 86_400_000L;
            for (int i = 0; i < rows.size(); i++) if (i >= MAX_RECORDS || rows.get(i).startedAt() < cutoff) {
                documents.delete(DETAILS, rows.get(i).id());
                documents.delete(SUMMARIES, rows.get(i).id());
                running.remove(rows.get(i).id());
            } else if ("RUNNING".equals(rows.get(i).outcome()) && clock.getAsLong() - rows.get(i).startedAt() > 1_800_000L) {
                var row = rows.get(i);
                var interrupted = new Summary(row.id(), row.connectionId(), row.channelId(), row.mode(), row.sentMessages() > 0 ? "PARTIAL" : "FAILED",
                        "RUN_INTERRUPTED", "轮次超过 30 分钟未结束，可能发生超时或进程重启。", row.preview(), row.batchSize(), row.sentMessages(),
                        row.startedAt(), clock.getAsLong(), clock.getAsLong() - row.startedAt(), row.traceId());
                documents.save(SUMMARIES, row.id(), JSON.convertValue(interrupted, Map.class));
                running.remove(row.id());
            }
        } catch (RuntimeException error) { warn(error); }
    }

    private List<Summary> summaries() {
        var rows = new ArrayList<Summary>();
        for (int page = 1; ; page++) {
            var batch = documents.findAll(SUMMARIES, page, 200);
            for (var row : batch) rows.add(JSON.convertValue(row, Summary.class));
            if (batch.size() < 200) return rows;
        }
    }

    @SuppressWarnings("unchecked") private synchronized void save(Recorder recorder) {
        try {
            // 记录已淘汰后，迟到的 AI future 不能重新插入一份无索引的详情。
            if (recorder.saved && documents.findById(SUMMARIES, recorder.id).isEmpty()) return;
            boolean inserted = !recorder.saved;
            var value = recorder.snapshot();
            if (value.summary().finishedAt() != 0) running.remove(recorder.id);
            documents.save(SUMMARIES, recorder.id, JSON.convertValue(value.summary(), Map.class));
            recorder.saved = true;
            documents.save(DETAILS, recorder.id, JSON.convertValue(value, Map.class));
            if (inserted && (++writes % 32 == 1 || documents.count(SUMMARIES) > MAX_RECORDS)) prune();
        } catch (RuntimeException error) { warn(error); }
    }
    private synchronized void warn(RuntimeException error) {
        if (clock.getAsLong() - warnedAt < 60_000) return;
        warnedAt = clock.getAsLong();
        LOG.log(Level.WARNING, "群聊触发记录保存或清理失败（不影响对话）：" + error.getClass().getSimpleName());
    }
    private static boolean matches(String filter, String value) { return filter == null || filter.isBlank() || filter.equals(value); }
    private synchronized void finished(String id) { running.remove(id); }
    static String text(Object value, int limit) {
        String raw = value == null ? "" : String.valueOf(value);
        raw = raw.replaceAll("(?i)Bearer\\s+[^\\s\"']+", "Bearer [已隐藏]")
                .replaceAll("\\bsk-[A-Za-z0-9_-]{10,}", "[密钥已隐藏]")
                .replaceAll("(?i)((?:api[_-]?key|password|secret|access[_-]?token|cookie)[\"']?\\s*[=:]\\s*[\"']?)[^\\s&,;\"']+", "$1[已隐藏]")
                .replaceAll("(?i)(https?://)[^/@\\s]+:[^/@\\s]+@", "$1[凭据已隐藏]@");
        return AiChatbotChatContext.clip(raw, limit);
    }
    private static Map<String, Object> safeData(Map<String, ?> data) {
        var result = new LinkedHashMap<String, Object>();
        data.entrySet().stream().limit(48).forEach(entry -> {
            if (!entry.getKey().matches("(?i).*(password|secret|apiKey|authorization|cookie|rawResponse).*"))
                result.put(text(entry.getKey(), 80), safeValue(entry.getValue(), 0));
        });
        try {
            if (JSON.writeValueAsString(result).length() > 8000) return Map.of("excerpt", text(JSON.writeValueAsString(result), 7900), "truncated", true);
        } catch (Exception ignored) { return Map.of("note", "详情无法序列化"); }
        return result;
    }
    private static Object safeValue(Object value, int depth) {
        if (value == null) return "";
        if (value instanceof Boolean || value instanceof Number) return value;
        if (depth < 2 && value instanceof List<?> rows) return rows.stream().limit(20).map(row -> safeValue(row, depth + 1)).toList();
        if (depth < 2 && value instanceof Map<?, ?> rows) {
            var result = new LinkedHashMap<String, Object>();
            rows.entrySet().stream().limit(16).forEach(row -> {
                String key = String.valueOf(row.getKey());
                if (!key.matches("(?i).*(password|secret|apiKey|authorization|cookie|rawResponse).*")) result.put(text(key, 80), safeValue(row.getValue(), depth + 1));
            });
            return result;
        }
        return text(value, 800);
    }

    static final class Recorder {
        private final AiChatbotTriggerTraceService owner;
        private final String id, connection, group, preview;
        private String mode;
        private final int batchSize;
        private final long startedAt;
        private String outcome = "RUNNING", reason = "", traceId = "", failureMessage = "";
        private int sent;
        private long finishedAt;
        private boolean saved;
        private final List<ContextMessage> context = new ArrayList<>();
        private final List<Stage> stages = new ArrayList<>();
        private Recorder(AiChatbotTriggerTraceService owner, String id, String connection, String group, String mode, int batchSize, String preview, long at) {
            this.owner = owner; this.id = id; this.connection = connection; this.group = group; this.mode = mode;
            this.batchSize = batchSize; this.preview = text(preview, 240); this.startedAt = at;
        }
        String traceId() { return traceId; }
        synchronized void mode(String value) { mode = value; }
        synchronized void traceId(String value) { traceId = text(value, 100); }
        synchronized void event(String code, String description, Map<String, ?> data) {
            if (owner == null || finishedAt != 0) return;
            if (stages.size() < 60) stages.add(new Stage(code, owner.clock.getAsLong(), text(description, 240), safeData(data)));
            owner.save(this);
        }
        synchronized void context(AiChatbotChatContext.Snapshot snapshot) {
            if (owner == null) return;
            var messages = new ArrayList<>(snapshot.history());
            snapshot.current().lines().filter(line -> line.startsWith("{")).forEach(line -> messages.add(new PluginAiChatMessage("user", line)));
            context.clear();
            for (var message : messages.subList(Math.max(0, messages.size() - 16), messages.size())) {
                try {
                    var row = JSON.readTree(message.content());
                    context.add(new ContextMessage(row.path("speakerRole").asText(message.role()), text(row.path("messageId").asText(), 200),
                            text(row.path("senderName").asText(row.path("senderId").asText()), 100),
                            text(row.path("content").asText() + (row.has("images") ? "\n图片：" + row.path("images").asText() : ""), 1000)));
                } catch (Exception ignored) { context.add(new ContextMessage(message.role(), "", "", text(message.content(), 1000))); }
            }
        }
        synchronized void delivered(List<String> ids, String content) {
            sent++;
            event("delivery", "平台已确认消息发送成功", Map.of("messageIds", ids, "content", text(content, 800), "sentMessages", sent));
        }
        synchronized void finish(String result, String why) {
            if (owner == null || finishedAt != 0) return;
            event("complete", "本轮处理结束", Map.of("outcome", result, "reason", why, "sentMessages", sent));
            outcome = result; reason = text(why, 300); finishedAt = owner.clock.getAsLong(); owner.finished(id); owner.save(this);
        }
        synchronized void failure(Throwable error) {
            if (finishedAt != 0) return;
            Throwable cause = error;
            while (cause.getCause() != null) cause = cause.getCause();
            String phase = stages.isEmpty() ? "" : stages.getLast().code();
            failureMessage = text(cause.getMessage(), 600);
            event("error", "本轮处理失败", Map.of("type", cause.getClass().getSimpleName(), "message", failureMessage, "failedStage", phase));
            String why = switch (phase) {
                case "decision_start", "decision_fallback_start", "decision_fallback_error", "decision_fallback_success" -> "DECISION_ERROR";
                case "draft_check_start", "draft_check_fallback_start", "draft_check_fallback_error", "draft_check_fallback_success" -> "DRAFT_CHECK_ERROR";
                case "agent_start", "agent_run", "agent_result" -> "AGENT_ERROR";
                case "send_start", "delivery", "send_guard" -> "DELIVERY_ERROR";
                default -> "EXECUTION_ERROR";
            };
            finish(sent > 0 ? "PARTIAL" : "FAILED", why);
        }
        synchronized void timedOut() {
            if (finishedAt != 0) return;
            failureMessage = "群聊轮次超过处理时限，已停止发送；迟到结果不会再发往群里。";
            event("timeout", failureMessage, Map.of("failedStage", stages.isEmpty() ? "" : stages.getLast().code()));
            finish(sent > 0 ? "PARTIAL" : "FAILED", "TURN_TIMEOUT");
        }
        synchronized void completeIfRunning() { if (finishedAt == 0) finish(sent > 0 ? "REPLIED" : "SKIPPED", sent > 0 ? "SENT" : "CANCELLED"); }
        synchronized void cancel() { finish(sent > 0 ? "PARTIAL" : "SKIPPED", "PLUGIN_DISABLED"); }
        private synchronized AiChatbotTriggerTrace snapshot() {
            long now = finishedAt == 0 ? owner.clock.getAsLong() : finishedAt;
            return new AiChatbotTriggerTrace(new Summary(id, connection, group, mode, outcome, reason, failureMessage, preview, batchSize,
                    sent, startedAt, finishedAt, Math.max(0, now - startedAt), traceId), List.copyOf(context), List.copyOf(stages));
        }
    }
}
