package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.graph.*;
import online.yudream.base.plugin.spi.system.memory.*;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static online.yudream.plugin.aichatbot.application.service.AiChatbotKnowledgeService.*;

/** 文档为权威，宿主管理 Neo4j 三元组投影与 Embedding；插件不接触连接和凭据。 */
public final class AiChatbotKnowledgeIndexService implements AutoCloseable {
    private static final String CONFIG = "knowledge-index-config", STATE = "knowledge-index-state", DIRTY = "knowledge-index-dirty";
    private final PluginDocumentStore documents;
    private final AiChatbotKnowledgeService knowledge;
    private final PluginGraphService graph;
    private final PluginSemanticMemoryService vectors;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("ai-chatbot-knowledge-index").factory());
    private final ThreadPoolExecutor queries = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), Thread.ofPlatform().daemon().name("ai-chatbot-knowledge-recall-", 0).factory());
    private final AtomicBoolean running = new AtomicBoolean(), rebuild = new AtomicBoolean(true);
    private final Semaphore vectorCalls = new Semaphore(6);
    private volatile boolean active = true;
    private volatile long lastAttemptAt, lastSuccessAt;
    private volatile String error = "", capabilityIdentity = "";

    public AiChatbotKnowledgeIndexService(PluginDocumentStore documents, AiChatbotKnowledgeService knowledge,
            PluginGraphService graph, PluginSemanticMemoryService vectors) {
        this.documents = documents; this.knowledge = knowledge; this.graph = graph; this.vectors = vectors;
    }

    public IndexSettings settings() {
        return documents.findById(CONFIG, "settings").map(row -> readSettings(row, IndexSettings.class)).orElseGet(IndexSettings::defaults);
    }
    public IndexSettings settings(IndexSettings value) {
        if (value == null) throw new IllegalArgumentException("索引设置不能为空");
        String provider = text(value.providerCode(), 100, "向量供应商", false), model = text(value.modelCode(), 100, "向量模型", false);
        if (provider.isEmpty() != model.isEmpty()) throw new IllegalArgumentException("请完整选择向量供应商和模型，或使用宿主首个可用向量模型");
        if (value.vectorEnabled() && !provider.isEmpty() && vectorStatus().models().stream().noneMatch(m -> provider.equals(m.providerCode()) && model.equals(m.modelCode())))
            throw new IllegalArgumentException("所选向量模型不可用，请在系统 AI 设置配置 Embedding 端点");
        var next = new IndexSettings(value.graphEnabled(), value.vectorEnabled(), provider, model);
        documents.save(CONFIG, "settings", map(next)); rebuild.set(true); return next;
    }
    public void requestRebuild() { rebuild.set(true); tick(); }
    public IndexStatus status() {
        var binding = graphStatus(); var vector = vectorStatus();
        return new IndexStatus(running.get(), binding.available(), vector.available(),
                binding.available() ? "已找到唯一授权图表" : graphError(binding.error()), vector.message(), vector.models(),
                knowledge.scan(DIRTY, null, null).size(), lastAttemptAt, lastSuccessAt, error);
    }
    public void tick() {
        if (!active || !running.compareAndSet(false, true)) return;
        try { worker.execute(() -> { try { reconcile(); } finally { running.set(false); } }); }
        catch (RejectedExecutionException ignored) { running.set(false); }
    }
    // 单个后台线程串行执行；每轮最多处理四个范围、五十次向量更新，未完成批次保留持久脏标记。
    void reconcile() {
        if (!active) return;
        lastAttemptAt = System.currentTimeMillis();
        try {
            IndexSettings config = settings(); var binding = graphStatus(); var semantic = vectorStatus();
            var model = model(config, semantic);
            String identity = digest(List.of(config, binding.available() ? binding.table().code() : "", model == null ? "" : List.of(model.providerCode(), model.modelCode())));
            if (!identity.equals(capabilityIdentity)) { capabilityIdentity = identity; rebuild.set(true); }
            if (rebuild.getAndSet(false)) {
                for (String scope : knowledge.indexScopes()) {
                    var state = documents.findById(STATE, scope).map(LinkedHashMap::new).orElseGet(LinkedHashMap::new);
                    state.put("scopeKey", scope);
                    state.remove("graphToken");
                    if (state.get("vectors") instanceof Map<?, ?> indexed) state.put("refreshVectors", new ArrayList<>(indexed.keySet()));
                    documents.save(STATE, scope, state); knowledge.dirty(scope);
                }
            }
            List<String> failures = new ArrayList<>();
            for (var dirty : knowledge.scan(DIRTY, null, null).stream().sorted(Comparator.comparing(row -> String.valueOf(row.getOrDefault("lastAttemptAt", "0")))).limit(4).toList()) {
                if (!active) return;
                String scope = String.valueOf(dirty.get("scopeKey")), token = String.valueOf(dirty.get("token"));
                try {
                    if (synchronize(scope, token, config, binding, semantic, model)) knowledge.clean(scope, token);
                } catch (RuntimeException ex) { failures.add(scope.equals("PUBLIC") ? "公共库：" + message(ex) : "群索引：" + message(ex)); }
                finally { attempted(scope, token); }
            }
            error = String.join("；", failures);
            if (error.isEmpty()) lastSuccessAt = System.currentTimeMillis();
        } catch (RuntimeException ex) { error = message(ex); }
    }

    private boolean synchronize(String scope, String token, IndexSettings config, PluginGraphBindingStatus binding,
            PluginSemanticMemoryStatus semantic, PluginSemanticMemoryModelOption model) {
        List<Entry> entries = knowledge.entries(scope).stream().filter(e -> "ACTIVE".equals(e.status())).sorted(Comparator.comparing(Entry::id)).toList();
        Map<String, Object> state = documents.findById(STATE, scope).map(LinkedHashMap::new).orElseGet(LinkedHashMap::new);
        state.put("scopeKey", scope);
        boolean complete = true; List<String> failures = new ArrayList<>();
        if (config.graphEnabled()) {
            if (!binding.available()) { complete = false; failures.add(graphError(binding.error())); }
            else if (!token.equals(state.get("graphToken"))) {
                var result = graph.replaceCompleteProjection(projection(scope, entries));
                if (!active) return false;
                if (!result.success()) { complete = false; failures.add(graphError(result.error())); }
                else state.put("graphToken", token);
            }
        }
        Map<String, Object> indexed = new LinkedHashMap<>();
        if (state.get("vectors") instanceof Map<?, ?> prior) prior.forEach((key, value) -> indexed.put(String.valueOf(key), value));
        Set<String> refresh = new HashSet<>();
        if (state.get("refreshVectors") instanceof List<?> ids) ids.forEach(id -> refresh.add(String.valueOf(id)));
        if (config.vectorEnabled()) {
            if (!semantic.available() || model == null) { complete = false; failures.add(model == null ? "没有可用的所选 Embedding 模型" : semantic.message()); }
            else {
                String namespace = vectorNamespace(scope, model), modelKey = model.providerCode() + "/" + model.modelCode();
                Set<String> wanted = new HashSet<>();
                entries.forEach(e -> wanted.add(vectorId(e)));
                int changes = 0;
                for (String id : new ArrayList<>(indexed.keySet())) {
                    if (!active || Thread.currentThread().isInterrupted()) throw new IllegalStateException("索引任务已停止");
                    if (!wanted.contains(id) || !namespace.equals(indexed.get(id))) {
                        if (++changes > 50) { complete = false; break; }
                        await(vectorCall(() -> vectors.delete(String.valueOf(indexed.get(id)), id))); indexed.remove(id);
                        refresh.remove(id); state.put("refreshVectors", new ArrayList<>(refresh));
                        state.put("vectors", indexed); documents.save(STATE, scope, state);
                    }
                }
                for (Entry entry : entries) {
                    if (!active || Thread.currentThread().isInterrupted()) throw new IllegalStateException("索引任务已停止");
                    String id = vectorId(entry);
                    if (namespace.equals(indexed.get(id)) && !refresh.contains(id)) continue;
                    if (++changes > 50) { complete = false; break; }
                    // 先保存写入意图；重启时仍能清理或重发中断的向量任务。
                    indexed.put(id, namespace); refresh.add(id); state.put("vectors", indexed);
                    state.put("refreshVectors", new ArrayList<>(refresh)); documents.save(STATE, scope, state);
                    await(vectorCall(() -> vectors.index(new PluginSemanticMemoryRecord(namespace, id, vectorText(entry), model.providerCode(), model.modelCode(),
                            Map.of("entryId", entry.id(), "revision", entry.revision(), "scope", scope, "model", modelKey)))));
                    if (!active) return false;
                    indexed.put(id, namespace); refresh.remove(id); state.put("refreshVectors", new ArrayList<>(refresh));
                    state.put("vectors", indexed); documents.save(STATE, scope, state);
                }
            }
        }
        state.put("vectors", indexed); documents.save(STATE, scope, state);
        if (!failures.isEmpty()) throw new IllegalStateException(String.join("；", failures));
        return complete;
    }
    private void attempted(String scope, String token) {
        if (!active) return;
        // 未完成范围排到后面，避免大群或不可用能力阻塞其他群。
        synchronized (knowledge) {
            documents.findById(DIRTY, scope).filter(row -> token.equals(row.get("token"))).ifPresent(row -> {
                var next = new LinkedHashMap<>(row); next.put("lastAttemptAt", String.format("%013d", System.currentTimeMillis())); documents.save(DIRTY, scope, next);
            });
        }
    }

    static PluginGraphCompleteProjection projection(String scope, List<Entry> entries) {
        Map<String, PluginGraphProjectionNode> nodes = new LinkedHashMap<>(); List<PluginGraphProjectionRelationship> edges = new ArrayList<>();
        for (Entry entry : entries) {
            String subject = entityId(entry.subject());
            nodes.putIfAbsent(subject, new PluginGraphProjectionNode(subject, "OBJECT", Map.of("name", entry.subject())));
            String target = entry.relatedSubject().isBlank() ? "value-" + digest(List.of(entry.id(), entry.content())) : entityId(entry.relatedSubject());
            nodes.putIfAbsent(target, new PluginGraphProjectionNode(target, entry.relatedSubject().isBlank() ? "VALUE" : "OBJECT",
                    entry.relatedSubject().isBlank() ? Map.of("text", chunks(entry.content())) : Map.of("name", entry.relatedSubject())));
            edges.add(new PluginGraphProjectionRelationship(entry.id(), "ASSERTION", subject, target,
                    Map.of("entryId", entry.id(), "revision", entry.revision(), "predicate", entry.relation(),
                            "context", chunks(entry.context()), "aliases", entry.aliases(), "kind", entry.kind(), "scope", scope)));
        }
        if (nodes.size() > 20_000 || edges.size() > 50_000) throw new IllegalStateException("该范围超出宿主完整图投影容量，请减少有效记忆后重建索引");
        return new PluginGraphCompleteProjection(graphNamespace(scope), "current", List.copyOf(nodes.values()), List.copyOf(edges));
    }

    public List<String> recall(String connection, String channel, String query, List<Entry> seeds, List<Entry> available) {
        if (!active) return List.of();
        Map<String, Double> partial = new ConcurrentHashMap<>();
        Future<List<String>> task;
        try { task = queries.submit(() -> retrieve(connection, channel, query, seeds, available, partial)); }
        catch (RejectedExecutionException ex) { return List.of(); }
        try { return task.get(2200, TimeUnit.MILLISECONDS); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); task.cancel(true); return List.of(); }
        catch (Exception ex) { task.cancel(true); return ranked(partial); }
    }
    private List<String> retrieve(String connection, String channel, String query, List<Entry> seeds, List<Entry> available, Map<String, Double> ranked) {
        IndexSettings config = settings(); var semantic = vectorStatus(); var selected = model(config, semantic);
        Map<String, Entry> current = new HashMap<>(); available.forEach(e -> current.put(e.id(), e));
        List<Entry> graphSeeds = new ArrayList<>(seeds);
        List<String> scopes = List.of(groupKey(connection, channel), "PUBLIC");
        if (config.vectorEnabled() && semantic.available() && selected != null) {
            List<CompletableFuture<List<PluginSemanticMemoryHit>>> pending = new ArrayList<>();
            for (String scope : scopes) pending.add(vectorCall(() -> vectors.search(new PluginSemanticMemoryQuery(vectorNamespace(scope, selected), query,
                    selected.providerCode(), selected.modelCode(), 12))));
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1200);
            for (int i = 0; i < pending.size(); i++) {
                try {
                    var hits = pending.get(i).get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                    for (int rank = 0; rank < hits.size(); rank++) {
                        var hit = hits.get(rank); if (hit.metadata() == null || !Double.isFinite(hit.score()) || hit.score() < .45) continue;
                        Entry entry = current.get(String.valueOf(hit.metadata().get("entryId")));
                        if (entry == null || !vectorId(entry).equals(hit.id()) || !scopes.get(i).equals(scopeKey(entry.connectionId(), entry.channelId()))
                                || !scopes.get(i).equals(hit.metadata().get("scope")) || number(hit.metadata().get("revision")) != entry.revision()) continue;
                        ranked.merge(entry.id(), 1.0 / (rank + 1), Double::sum); graphSeeds.add(entry);
                    }
                } catch (InterruptedException ex) { Thread.currentThread().interrupt(); return List.of(); }
                catch (Exception ignored) { /* 向量异常不影响关键词/图谱召回。 */ }
            }
        }
        if (config.graphEnabled() && !graphSeeds.isEmpty() && graphStatus().available()) {
            for (String scope : scopes) {
                Set<String> entities = new HashSet<>();
                graphSeeds.stream().filter(e -> scope.equals(scopeKey(e.connectionId(), e.channelId()))).limit(12).forEach(e -> {
                    entities.add(entityId(e.subject())); if (!e.relatedSubject().isBlank()) entities.add(entityId(e.relatedSubject()));
                });
                if (entities.isEmpty()) continue;
                for (int page = 1; page <= 500 && !Thread.currentThread().isInterrupted(); page++) {
                    var view = graph.readProjection(new PluginGraphProjectionReadRequest(graphNamespace(scope), "current", 1, 1, page, 100));
                    if (!view.success()) break;
                    for (var edge : view.relationships().records()) {
                        if (!entities.contains(edge.sourceId()) && !entities.contains(edge.targetId())) continue;
                        Entry entry = current.get(edge.id());
                        if (entry != null && scope.equals(scopeKey(entry.connectionId(), entry.channelId())) && edge.properties() != null
                                && number(edge.properties().get("revision")) == entry.revision()
                                && entityId(entry.subject()).equals(edge.sourceId())
                                && (entry.relatedSubject().isBlank() ? "value-" + digest(List.of(entry.id(), entry.content())) : entityId(entry.relatedSubject())).equals(edge.targetId()))
                            ranked.merge(entry.id(), .35, Double::sum);
                    }
                    if ((long) page * 100 >= view.relationships().total()) break;
                }
            }
        }
        return ranked(ranked);
    }
    private List<String> ranked(Map<String, Double> values) { return values.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry::getKey)).map(Map.Entry::getKey).toList(); }

    private PluginGraphBindingStatus graphStatus() {
        try { return graph.bindingStatus(); }
        catch (RuntimeException ex) { return PluginGraphBindingStatus.unavailable(PluginGraphErrorCode.CAPABILITY_UNAVAILABLE, "图谱能力暂不可用"); }
    }
    private PluginSemanticMemoryStatus vectorStatus() {
        try { return vectors.status(); }
        catch (RuntimeException ex) { return PluginSemanticMemoryStatus.unavailable("向量能力暂不可用"); }
    }
    private PluginSemanticMemoryModelOption model(IndexSettings settings, PluginSemanticMemoryStatus status) {
        return status.models().stream().filter(m -> settings.providerCode().isBlank() || (settings.providerCode().equals(m.providerCode()) && settings.modelCode().equals(m.modelCode()))).findFirst().orElse(null);
    }
    static String graphNamespace(String scope) { return "ai-chatbot-knowledge-" + digest(scope); }
    static String vectorNamespace(String scope, PluginSemanticMemoryModelOption model) { return "ai-chatbot-knowledge-" + digest(List.of(scope, model.providerCode(), model.modelCode())); }
    static String vectorId(Entry entry) { return entry.id() + ":" + entry.revision(); }
    static String entityId(String subject) { return "entity-" + digest(normalized(subject)); }
    private static List<String> chunks(String text) { List<String> parts = new ArrayList<>(); for (int i = 0; i < text.length(); i += 128) parts.add(text.substring(i, Math.min(i + 128, text.length()))); return parts; }
    private String vectorText(Entry entry) { return entry.subject() + "（" + String.join("、", entry.aliases()) + "） " + entry.relation() + "：" + entry.content() + (entry.relatedSubject().isBlank() ? "" : "；关联对象：" + entry.relatedSubject()) + "；语境：" + entry.context(); }
    // 宿主的异步请求不一定支持取消；挂起请求占住配额直到真实结束，避免超时重试无限累积。
    private <T> CompletableFuture<T> vectorCall(Supplier<CompletionStage<T>> action) {
        if (!vectorCalls.tryAcquire()) return CompletableFuture.failedFuture(new IllegalStateException("向量请求繁忙，等待已有请求完成"));
        try {
            var future = action.get().toCompletableFuture();
            future.whenComplete((result, failure) -> vectorCalls.release()); return future;
        } catch (RuntimeException ex) { vectorCalls.release(); return CompletableFuture.failedFuture(ex); }
    }
    private void await(CompletionStage<Void> action) {
        try { action.toCompletableFuture().get(15, TimeUnit.SECONDS); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException("索引任务已停止", ex); }
        catch (Exception ex) { throw new IllegalStateException("向量索引提交失败或超时", ex); }
    }
    private static long number(Object value) { return value instanceof Number n ? n.longValue() : -1; }
    private static String graphError(PluginGraphError error) { return error == null ? "图谱能力不可用" : error.code() + ": " + error.message(); }
    private static String message(Throwable ex) { String value = ex.getMessage() == null ? "索引同步失败" : ex.getMessage(); return value.substring(0, Math.min(400, value.length())); }
    @Override public void close() { active = false; worker.shutdownNow(); queries.shutdownNow(); }
}
