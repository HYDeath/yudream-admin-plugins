package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.ai.PluginAiService;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.*;
import online.yudream.plugin.aichatbot.infrastructure.knowledge.AiChatbotKnowledgeWebClient;
import online.yudream.plugin.aichatbot.infrastructure.knowledge.AiChatbotKnowledgeWebClient.Candidate;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;

/** 有界持久消息缓冲及后台工作队列；定时采集与聊天回复相互独立。 */
public final class AiChatbotKnowledgeAutomation implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(AiChatbotKnowledgeAutomation.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INBOX = "knowledge-inbox", STATE = "knowledge-job", CONFIG = "knowledge-trends";
    private final PluginDocumentStore documents;
    private final AiChatbotKnowledgeService knowledge;
    private final AiChatbotPolicyService policies;
    private final AiChatbotKnowledgeWebClient web;
    private final AiChatbotKnowledgeExtractor extractor;
    private final AiChatbotModelFallback models;
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), Thread.ofPlatform().daemon().name("ai-chatbot-knowledge-", 0).factory());
    private volatile boolean active = true;

    public AiChatbotKnowledgeAutomation(PluginDocumentStore documents, AiChatbotKnowledgeService knowledge,
            AiChatbotPolicyService policies, PluginAiService ai, AiChatbotKnowledgeWebClient web) {
        this(documents, knowledge, policies, ai, web, new AiChatbotModelFallback());
    }

    public AiChatbotKnowledgeAutomation(PluginDocumentStore documents, AiChatbotKnowledgeService knowledge,
            AiChatbotPolicyService policies, PluginAiService ai, AiChatbotKnowledgeWebClient web, AiChatbotModelFallback models) {
        this.documents = documents; this.knowledge = knowledge; this.policies = policies; this.web = web; this.models = models;
        this.extractor = new AiChatbotKnowledgeExtractor(ai, knowledge, () -> active, models);
    }

    public synchronized void observe(String connection, String channel, String platformUser, String messageId, String content) {
        if (!active || !knowledge.settings(connection, channel).enabled() || content == null || content.isBlank()) return;
        String key = AiChatbotKnowledgeService.groupKey(connection, channel);
        List<Evidence> rows = inbox(key);
        String id = messageId == null || messageId.isBlank() ? UUID.randomUUID().toString() : messageId;
        if (rows.stream().anyMatch(e -> e.id().equals(id))) return;
        rows.add(new Evidence(id, AiChatbotKnowledgeService.safe(platformUser), content.substring(0, Math.min(1500, content.length())), "", System.currentTimeMillis()));
        if (rows.size() > 500) {
            int dropped = rows.size() - 500; rows = new ArrayList<>(rows.subList(dropped, rows.size()));
            var state = state(key); state.put("dropped", number(state, "dropped") + dropped); documents.save(STATE, key, state);
        }
        saveInbox(key, connection, channel, rows);
    }

    public TrendSettings trendSettings() {
        return documents.findById(CONFIG, "settings").map(row -> AiChatbotKnowledgeService.readSettings(row, TrendSettings.class)).orElseGet(TrendSettings::defaults);
    }
    public synchronized TrendSettings trendSettings(TrendSettings value) {
        if (value == null || value.sources() == null || value.sources().size() > 4 || !AiChatbotKnowledgeWebClient.SOURCES.containsAll(value.sources())) throw new IllegalArgumentException("热榜来源无效");
        value.models().validate();
        AiChatbotKnowledgeService.range(value.intervalHours(), 1, 168, "采集间隔");
        AiChatbotKnowledgeService.range(value.dailyLimit(), 1, 200, "每日候选上限");
        if (value.enabled() && value.sources().isEmpty()) throw new IllegalArgumentException("至少选择一个热榜来源");
        String endpoint = AiChatbotKnowledgeService.text(value.searchEndpoint(), 1000, "搜索地址", false);
        if (!endpoint.isEmpty()) online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient.publicUri(endpoint);
        TrendSettings next = new TrendSettings(value.enabled(), value.sources().stream().distinct().toList(), value.intervalHours(), value.dailyLimit(),
                value.enrichWeb(), endpoint, value.models().providerCode(), value.models().modelCode(), value.models());
        documents.save(CONFIG, "settings", AiChatbotKnowledgeService.map(next)); return next;
    }

    public void tick() {
        if (!active) return;
        try {
            var groups = knowledge.scan(INBOX, null, null).stream().sorted(Comparator.comparingLong(row -> number(state(AiChatbotKnowledgeService.groupKey(String.valueOf(row.get("connectionId")), String.valueOf(row.get("channelId")))), "lastAttemptAt"))).toList();
            for (var row : groups) {
                String connection = String.valueOf(row.get("connectionId")), channel = String.valueOf(row.get("channelId"));
                var settings = knowledge.settings(connection, channel);
                var policy = policies.get(connection, channel);
                // 仅 @ 模式不把群聊送去提取知识，升级前积压的消息也不再自动处理。
                if (!settings.enabled() || !settings.autoExtract() || !policy.enabled() || policy.conversation().mentionOnly()) continue;
                String key = AiChatbotKnowledgeService.groupKey(connection, channel); List<Evidence> messages = inbox(key);
                if (messages.isEmpty()) continue;
                if (!due(state(key), 60_000L)) continue;
                if (messages.size() >= settings.batchSize() || System.currentTimeMillis() - messages.getFirst().occurredAt() >= settings.intervalMinutes() * 60_000L)
                    submit(key, () -> extractGroup(connection, channel));
            }
            TrendSettings trends = trendSettings();
            if (trends.enabled() && due(state("PUBLIC"), trends.intervalHours() * 3_600_000L))
                submit("PUBLIC", this::collectTrends);
        } catch (RuntimeException error) { LOG.log(Level.WARNING, "群知识调度失败", error); }
    }

    public Status extractNow(String connection, String channel) {
        if (!knowledge.settings(connection, channel).enabled() || !policies.get(connection, channel).enabled()) throw new IllegalArgumentException("该群记忆或聊天策略已停用");
        if (inbox(AiChatbotKnowledgeService.groupKey(connection, channel)).isEmpty()) throw new IllegalArgumentException("暂无待整理的群消息");
        models.retryNow("memory:" + connection + ":" + channel);
        submit(AiChatbotKnowledgeService.groupKey(connection, channel), () -> extractGroup(connection, channel));
        return status(connection, channel);
    }
    public Status collectNow() {
        if (!trendSettings().enabled()) throw new IllegalArgumentException("热榜采集已停用");
        models.retryNow("memory::");
        submit("PUBLIC", this::collectTrends); return status("", "");
    }
    public synchronized Status status(String connection, String channel) {
        String key = AiChatbotKnowledgeService.scopeKey(connection, channel); var row = state(key);
        return new Status(running.contains(key), number(row, "lastAttemptAt"), number(row, "lastSuccessAt"), String.valueOf(row.getOrDefault("error", "")),
                number(row, "processed"), key.equals("PUBLIC") ? 0 : inbox(key).size(), number(row, "dropped"),
                (int) number(row, "lastLearned"), (int) number(row, "consecutiveFailures"), number(row, "nextRetryAt"), (int) number(row, "lastRejected"));
    }
    public List<SourceStatus> sourceStatuses() {
        return AiChatbotKnowledgeWebClient.SOURCES.stream().sorted().map(source -> {
            var row = state("source:" + source);
            return new SourceStatus(source, number(row, "lastAttemptAt"), number(row, "lastSuccessAt"), String.valueOf(row.getOrDefault("error", "")), (int) number(row, "count"));
        }).toList();
    }

    private void submit(String key, Runnable action) {
        if (!active || !running.add(key)) return;
        try { workers.execute(() -> {
            try { if (active) { start(key); action.run(); if (active) finish(key, ""); } }
            catch (RuntimeException error) { if (active) finish(key, message(error)); LOG.log(Level.WARNING, "知识后台任务失败：" + key, error); }
            finally { running.remove(key); }
        }); }
        catch (RejectedExecutionException error) { running.remove(key); throw new IllegalStateException("知识任务队列繁忙，请稍后重试"); }
    }
    private void extractGroup(String connection, String channel) {
        var settings = knowledge.settings(connection, channel); if (!settings.enabled()) return;
        String key = AiChatbotKnowledgeService.groupKey(connection, channel);
        List<Evidence> batch;
        synchronized (this) { batch = List.copyOf(inbox(key).stream().limit(settings.batchSize()).toList()); }
        if (batch.isEmpty()) return;
        var policy = policies.get(connection, channel);
        var result = extractor.extractResult(connection, channel, batch, "CHAT", policy.memoryModels(),
                () -> knowledge.settings(connection, channel).enabled() && policies.get(connection, channel).enabled());
        synchronized (this) {
            if (!active || !knowledge.settings(connection, channel).enabled()) return;
            Set<String> done = new HashSet<>(batch.stream().map(Evidence::id).toList());
            saveInbox(key, connection, channel, inbox(key).stream().filter(e -> !done.contains(e.id())).toList());
            increment(key, batch.size(), result.learned(), result.rejected());
        }
    }

    private void collectTrends() {
        TrendSettings settings = trendSettings(); if (!settings.enabled()) return;
        String day = LocalDate.now(ZoneOffset.UTC).toString();
        Map<String, Object> budget = documents.findById(CONFIG, "budget").map(LinkedHashMap::new).orElseGet(LinkedHashMap::new);
        int used = day.equals(budget.get("day")) ? (int) number(budget, "used") : 0;
        int allowance = Math.min(5, settings.dailyLimit() - used);
        if (allowance <= 0) throw new IllegalStateException("今日热梗候选处理数量已达上限（UTC 日界）");
        List<Candidate> candidates = new ArrayList<>(); List<String> failures = new ArrayList<>();
        for (String source : settings.sources()) {
            if (!active || !trendSettings().enabled()) return;
            String key = "source:" + source; start(key);
            try {
                var fetched = web.collect(source); candidates.addAll(fetched);
                synchronized (this) { var state = state(key); state.put("count", fetched.size()); documents.save(STATE, key, state); }
                finish(key, "");
            } catch (RuntimeException error) { finish(key, message(error)); failures.add(source + "：" + message(error)); }
        }
        if (candidates.isEmpty()) throw new IllegalStateException(String.join("；", failures));
        long refreshBefore = System.currentTimeMillis() - 7L * 86_400_000L;
        candidates = candidates.stream().filter(c -> documents.findById("knowledge-trend-seen", candidateKey(c))
                .map(row -> number(row, "processedAt") < refreshBefore).orElse(true)).toList();
        var selected = extractor.selectTrends(candidates, allowance, settings.models(), () -> trendSettings().enabled());
        int attempted = 0;
        for (Candidate candidate : selected) {
            if (!active || !trendSettings().enabled()) break;
            // 在调用 AI 前持久化额度；失败和手动重试也不能绕过每日成本限制。
            attempted++; documents.save(CONFIG, "budget", Map.of("day", day, "used", used + attempted));
            List<Evidence> evidence = web.evidence(candidate, settings.enrichWeb(), settings.searchEndpoint());
            var result = extractor.extractResult("", "", evidence, "WEB", settings.models(), () -> trendSettings().enabled());
            int learned = result.learned();
            if (!active || !trendSettings().enabled()) return;
            if (result.accepted() == 0 && knowledge.remember("", "", candidate.title(), "MEME", List.of(), "待补充解释", "热榜出现此表达，含义与出处尚待确认。", "", "",
                    "WEB", List.of(evidence.getFirst()), .4, true)) learned++;
            documents.save("knowledge-trend-seen", candidateKey(candidate), Map.of("source", candidate.source(), "processedAt", System.currentTimeMillis()));
            increment("PUBLIC", 1, learned, result.rejected());
        }
        if (!failures.isEmpty()) throw new IllegalStateException("部分来源采集失败；其他来源已处理。" + String.join("；", failures));
    }
    private String candidateKey(Candidate candidate) { return AiChatbotKnowledgeService.digest(List.of(candidate.source(), candidate.id(), candidate.description())); }
    private synchronized List<Evidence> inbox(String key) {
        Object rows = documents.findById(INBOX, key).map(row -> row.get("messages")).orElse(List.of());
        List<Evidence> result = new ArrayList<>(); if (rows instanceof List<?> list) for (Object row : list) result.add(JSON.convertValue(row, Evidence.class)); return result;
    }
    private void saveInbox(String key, String connection, String channel, List<Evidence> rows) {
        documents.save(INBOX, key, Map.of("connectionId", connection, "channelId", channel, "messages", rows.stream().map(AiChatbotKnowledgeService::map).toList()));
    }
    private synchronized Map<String, Object> state(String key) { return documents.findById(STATE, key).map(LinkedHashMap::new).orElseGet(LinkedHashMap::new); }
    private boolean due(Map<String, Object> row, long interval) {
        long now = System.currentTimeMillis();
        if (!String.valueOf(row.getOrDefault("error", "")).isBlank()) {
            long retryAt = number(row, "nextRetryAt");
            return now >= (retryAt > 0 ? retryAt : number(row, "lastAttemptAt") + 60_000L);
        }
        return now - number(row, "lastAttemptAt") >= interval;
    }
    private synchronized void start(String key) {
        var row = state(key); row.put("lastAttemptAt", System.currentTimeMillis()); row.put("error", "");
        row.put("lastLearned", 0); row.put("lastRejected", 0); row.put("nextRetryAt", 0); documents.save(STATE, key, row);
    }
    private synchronized void finish(String key, String error) {
        var row = state(key); row.put("error", error);
        if (error.isEmpty()) {
            row.put("lastSuccessAt", System.currentTimeMillis()); row.put("consecutiveFailures", 0); row.put("nextRetryAt", 0);
        } else {
            long failures = Math.min(30, number(row, "consecutiveFailures") + 1);
            row.put("consecutiveFailures", failures);
            row.put("nextRetryAt", System.currentTimeMillis() + Math.min(30, 1L << (int) Math.min(5, failures - 1)) * 60_000L);
        }
        documents.save(STATE, key, row);
    }
    private synchronized void increment(String key, long amount, int learned, int rejected) {
        var row = state(key); row.put("processed", number(row, "processed") + amount);
        row.put("lastLearned", number(row, "lastLearned") + learned);
        row.put("lastRejected", number(row, "lastRejected") + rejected); documents.save(STATE, key, row);
    }
    private long number(Map<String, Object> row, String key) { return row.get(key) instanceof Number n ? n.longValue() : 0; }
    private String message(Throwable error) { return AiChatbotKnowledgeExtractor.failureMessage(error); }
    @Override public synchronized void close() { active = false; workers.shutdownNow(); running.clear(); }
}
