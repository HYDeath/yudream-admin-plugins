package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotMemoryProfile;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/** 分页游标轮询全部画像；独立工作线程、有界队列、持久失败退避，不阻塞聊天与定时器。 */
public final class AiChatbotProfileAutomationService implements AutoCloseable {
    public static final String STATES = "profile-analysis-state";
    private static final Logger LOG = Logger.getLogger(AiChatbotProfileAutomationService.class.getName());
    private final AiChatbotMemoryProfileService profiles;
    private final AiChatbotPolicyService policies;
    private final AiChatbotProfileAnalysisService analysis;
    private final PluginDocumentStore documents;
    private final LongSupplier clock;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8),
            Thread.ofPlatform().daemon().name("ai-profile-worker-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());
    private long cursor;
    private volatile boolean closed;

    public AiChatbotProfileAutomationService(AiChatbotMemoryProfileService profiles, AiChatbotPolicyService policies,
            AiChatbotProfileAnalysisService analysis, PluginDocumentStore documents) { this(profiles, policies, analysis, documents, System::currentTimeMillis); }
    AiChatbotProfileAutomationService(AiChatbotMemoryProfileService profiles, AiChatbotPolicyService policies,
            AiChatbotProfileAnalysisService analysis, PluginDocumentStore documents, LongSupplier clock) {
        this.profiles = profiles; this.policies = policies; this.analysis = analysis; this.documents = documents; this.clock = clock;
    }
    public synchronized void tick() {
        if (closed) return;
        try {
            int scanned = 0, accepted = 0;
            while (scanned < 100 && accepted < 2 && inFlight.size() < 10) {
                int page = (int) (cursor / 100) + 1, offset = (int) (cursor % 100);
                var result = profiles.page(page, 100);
                if (offset >= result.records().size()) { cursor = 0; break; }
                for (int index = offset; index < result.records().size() && scanned < 100 && accepted < 2; index++) {
                    var profile = result.records().get(index); cursor++; scanned++;
                    if (!due(profile, clock.getAsLong()) || !inFlight.add(profile.id())) continue;
                    try { workers.execute(() -> run(profile.id())); accepted++; }
                    catch (RejectedExecutionException error) { inFlight.remove(profile.id()); return; }
                }
                if (cursor >= result.total()) { cursor = 0; break; }
            }
        } catch (RuntimeException error) { LOG.warning("[AI 群聊] 自动画像轮询失败：" + error.getClass().getSimpleName()); }
    }
    private boolean due(AiChatbotMemoryProfile profile, long now) {
        var policy = policies.get(profile.connectionId(), profile.channelId());
        if (!profile.enabled() || !policy.enabled() || policy.conversation().mentionOnly() || policy.profileAutoAnalysisIntervalMinutes() <= 0 || profile.lastActivityAt() <= profile.lastAnalyzedAt()) return false;
        if (profile.lastAnalyzedAt() > 0 && now - profile.lastAnalyzedAt() < policy.profileAutoAnalysisIntervalMinutes() * 60_000L) return false;
        var state = documents.findById(STATES, profile.id()).orElse(Map.of());
        if (number(state.get("nextAttemptAt")) > now) return false;
        return analysis.evidenceCount(profile) >= policy.profileAnalysisMessageCount();
    }
    private void run(String id) {
        try {
            if (closed) return;
            var profile = profiles.get(id);
            if (!due(profile, clock.getAsLong())) return;
            var previous = documents.findById(STATES, id).orElse(Map.of());
            long attempt = clock.getAsLong();
            state(id, "RUNNING", attempt, 0, number(previous.get("failures")), "");
            try {
                analysis.analyze(id);
                state(id, "COMPLETED", attempt, 0, 0, "");
            } catch (RuntimeException error) {
                long failures = Math.min(10, number(previous.get("failures")) + 1);
                long delay = Math.min(3600_000, 60_000L << (int) (failures - 1));
                state(id, "FAILED", attempt, clock.getAsLong() + delay, failures, safeError(error));
            }
        } catch (RuntimeException error) { LOG.warning("[AI 群聊] 自动画像任务退出：" + error.getClass().getSimpleName()); }
        finally { inFlight.remove(id); }
    }
    private synchronized void state(String id, String status, long attempt, long next, long failures, String error) {
        if (closed) return;
        documents.save(STATES, id, Map.of("profileId", id, "status", status, "lastAttemptAt", attempt, "nextAttemptAt", next,
                "failures", failures, "error", error, "updatedAt", clock.getAsLong()));
    }
    public Map<String, Object> status(String id) {
        var profile = profiles.get(id);
        var policy = policies.get(profile.connectionId(), profile.channelId());
        var result = new LinkedHashMap<>(documents.findById(STATES, id).orElse(Map.of("profileId", id, "status", "WAITING")));
        if ("RUNNING".equals(result.get("status")) && !inFlight.contains(id)) {
            result.put("status", "WAITING");
        }
        boolean enabled = profile.enabled() && policy.enabled() && !policy.conversation().mentionOnly() && policy.profileAutoAnalysisIntervalMinutes() > 0;
        result.put("enabled", enabled);
        result.put("intervalMinutes", policy.profileAutoAnalysisIntervalMinutes());
        result.put("requiredMessages", policy.profileAnalysisMessageCount());
        if (!enabled) {
            result.put("status", "DISABLED");
            result.put("reason", !profile.enabled() ? "该成员画像已停用" : !policy.enabled() ? "该群聊天策略已停用" : "该群自动分析间隔为 0，自动分析已关闭");
        } else {
            long count = analysis.evidenceCount(profile);
            result.put("evidenceCount", count);
            result.put("reason", count < policy.profileAnalysisMessageCount() ? "等待积累足够的新发言" : "按群策略间隔检查，有新证据时自动分析");
        }
        return result;
    }
    private static long number(Object value) { return value instanceof Number n ? n.longValue() : 0; }
    private static String safeError(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        String text = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        text = text.replaceAll("(?i)(Bearer|api[_ -]?key|token|password)\\s*[:= ]\\s*[^\\s,;]+", "$1 ***");
        return text.substring(0, Math.min(400, text.length()));
    }
    @Override public synchronized void close() {
        closed = true; workers.shutdownNow(); inFlight.clear();
    }
}
