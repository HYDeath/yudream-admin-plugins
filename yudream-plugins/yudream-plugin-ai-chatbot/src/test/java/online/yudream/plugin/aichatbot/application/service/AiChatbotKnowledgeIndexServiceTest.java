package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.graph.*;
import online.yudream.base.plugin.spi.system.memory.*;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.*;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static online.yudream.plugin.aichatbot.application.service.AiChatbotKnowledgeIndexService.*;
import static online.yudream.plugin.aichatbot.application.service.AiChatbotKnowledgeService.*;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotKnowledgeIndexServiceTest {
    private final ChatbotTestSupport.Documents documents = new ChatbotTestSupport.Documents();
    private final AiChatbotKnowledgeService knowledge = new AiChatbotKnowledgeService(documents);
    private final Map<String, PluginGraphCompleteProjection> projections = new HashMap<>();
    private final Map<String, PluginSemanticMemoryRecord> records = new ConcurrentHashMap<>();
    private final List<String> searches = new CopyOnWriteArrayList<>();
    private final List<String> deleted = new ArrayList<>();
    private Runnable onProjection = () -> { };
    private final PluginSemanticMemoryModelOption model = new PluginSemanticMemoryModelOption("embedding", "向量供应商", "embed-v1", "向量模型");
    private final PluginGraphService graph = ChatbotTestSupport.proxy(PluginGraphService.class, (method, args) -> switch (method) {
        case "bindingStatus" -> PluginGraphBindingStatus.available(new PluginGraphTable("authorized", "唯一绑定图表", ""));
        case "replaceCompleteProjection" -> {
            var projection = (PluginGraphCompleteProjection) args[0];
            projections.put(projection.namespace(), projection); onProjection.run();
            yield new PluginGraphProjectionResult(true, projection.namespace(), projection.nodes().size(), projection.relationships().size(), null);
        }
        case "readProjection" -> {
            var request = (PluginGraphProjectionReadRequest) args[0]; var projection = projections.get(request.namespace());
            if (projection == null) yield new PluginGraphProjectionView(true, request.namespace(), "current", PluginGraphProjectionPage.empty(1, 1), PluginGraphProjectionPage.empty(1, 100), null);
            var slice = projection.relationships().stream().skip((long) (request.relationshipPage() - 1) * request.relationshipSize()).limit(request.relationshipSize()).toList();
            yield new PluginGraphProjectionView(true, request.namespace(), "current", PluginGraphProjectionPage.empty(1, 1), new PluginGraphProjectionPage<>(slice, projection.relationships().size(), request.relationshipPage(), request.relationshipSize()), null);
        }
        default -> throw new AssertionError("不能枚举或选择宿主图表：" + method);
    });
    private final PluginSemanticMemoryService vectors = ChatbotTestSupport.proxy(PluginSemanticMemoryService.class, (method, args) -> switch (method) {
        case "status" -> new PluginSemanticMemoryStatus(true, "配置可用", List.of(model));
        case "index" -> { var record = (PluginSemanticMemoryRecord) args[0]; records.put(record.id(), record); yield CompletableFuture.completedFuture(null); }
        case "delete" -> { deleted.add((String) args[1]); records.remove(args[1]); yield CompletableFuture.completedFuture(null); }
        case "search" -> {
            var query = (PluginSemanticMemoryQuery) args[0]; searches.add(query.namespace());
            // 故意混入其他群/旧修订，插件必须重新核对范围与版本。
            yield CompletableFuture.completedFuture(records.values().stream().filter(r -> r.content().startsWith("星港"))
                    .map(r -> new PluginSemanticMemoryHit(r.id(), "不能信任的索引正文", .91, r.metadata())).toList());
        }
        default -> throw new AssertionError(method);
    });
    private Entry add(String channel, String subject, String relation, String content, String target, String status) {
        return knowledge.save(new Save("", "c", channel, subject, "THING", List.of(), relation, content, target, "", status, false, 0), "admin");
    }
    private Save update(Entry e, String content, String status) {
        return new Save(e.id(), e.connectionId(), e.channelId(), e.subject(), e.kind(), e.aliases(), e.relation(), content, e.relatedSubject(), e.context(), status, true, e.revision());
    }
    @Test void savedSettingsSurviveDocumentMetadataAndRestartWithoutBlockingIndexing() {
        Entry entry = add("g", "星港", "描述", "有效内容", "", "ACTIVE");
        var expected = new IndexSettings(false, true, model.providerCode(), model.modelCode());
        try (var index = new AiChatbotKnowledgeIndexService(documents, knowledge, graph, vectors)) {
            assertEquals(IndexSettings.defaults(), index.settings());
            assertEquals(expected, index.settings(expected));
            assertEquals("settings", documents.findById("knowledge-index-config", "settings").orElseThrow().get("id"));
            assertEquals(expected, index.settings());
            assertEquals(Set.of("graphEnabled", "vectorEnabled", "providerCode", "modelCode"), map(index.settings()).keySet());
        }
        try (var restarted = new AiChatbotKnowledgeIndexService(documents, knowledge, graph, vectors)) {
            assertEquals(expected, restarted.settings());
            restarted.reconcile();
            assertEquals("", restarted.status().error());
            assertEquals(0, restarted.status().pendingScopes());
            assertTrue(records.containsKey(vectorId(entry)));
            assertTrue(projections.isEmpty(), "重启后仍应遵守已保存的图谱关闭配置");
            assertEquals("settings", documents.findById("knowledge-index-config", "settings").orElseThrow().get("id"));
        }
    }
    @Test void unexpectedConfigurationFieldsStillFailValidation() {
        try (var index = new AiChatbotKnowledgeIndexService(documents, knowledge, graph, vectors)) {
            var invalid = map(IndexSettings.defaults()); invalid.put("vectorEnabeld", true);
            documents.save("knowledge-index-config", "settings", invalid);
            var error = assertThrows(IllegalArgumentException.class, index::settings);
            assertTrue(error.getMessage().contains("vectorEnabeld"));
        }
    }
    @Test void semanticSeedsExpandThroughScopedTriplesAndUntrustedHitsAreRevalidated() {
        Entry seed = add("g", "星港", "维护者", "由小白维护", "小白", "ACTIVE");
        Entry related = add("g", "小白", "爱好", "热爱红石", "", "ACTIVE");
        Entry pending = add("g", "小白", "身份", "未证实内容", "", "PENDING");
        Entry foreign = add("another", "星港", "维护者", "其他群秘密", "小白", "ACTIVE");
        try (var index = new AiChatbotKnowledgeIndexService(documents, knowledge, graph, vectors)) {
            knowledge.configureIndexes(index); index.reconcile();
            var hits = knowledge.search("c", "g", "这地方由谁负责", 20);
            assertTrue(hits.stream().anyMatch(e -> e.id().equals(seed.id())));
            assertTrue(hits.stream().anyMatch(e -> e.id().equals(related.id())));
            assertFalse(hits.stream().anyMatch(e -> e.id().equals(pending.id()) || e.id().equals(foreign.id())));
            assertFalse(hits.stream().anyMatch(e -> e.content().contains("不能信任")));
            assertTrue(searches.contains(vectorNamespace(groupKey("c", "g"), model)));
            assertTrue(searches.contains(vectorNamespace("PUBLIC", model)));
            assertFalse(searches.contains(vectorNamespace(groupKey("c", "another"), model)));
            var projection = projections.get(graphNamespace(groupKey("c", "g")));
            assertEquals(2, projection.relationships().size());
            assertEquals(entityId("星港"), projection.relationships().stream().filter(e -> e.id().equals(seed.id())).findFirst().orElseThrow().sourceId());
            assertEquals(0, index.status().pendingScopes());
        }
    }
    @Test void lateChangesStayDirtyAndDeletedOrOldRevisionsNeverBecomeRecall() {
        Entry initial = add("g", "星港", "描述", "最初内容", "", "ACTIVE");
        AtomicBoolean once = new AtomicBoolean();
        onProjection = () -> { if (once.compareAndSet(false, true)) knowledge.save(update(initial, "管理员已修正", "ACTIVE"), "admin"); };
        try (var index = new AiChatbotKnowledgeIndexService(documents, knowledge, graph, vectors)) {
            knowledge.configureIndexes(index); index.reconcile();
            assertEquals(1, index.status().pendingScopes());
            assertTrue(knowledge.search("c", "g", "完全不同的问法", 20).isEmpty(), "旧修订向量必须被拒绝");
            index.reconcile();
            assertTrue(deleted.contains(vectorId(initial)));
            Entry updated = knowledge.get(initial.id());
            assertEquals("管理员已修正", knowledge.search("c", "g", "完全不同的问法", 20).getFirst().content());
            knowledge.delete(updated.id(), updated.revision(), true);
            assertTrue(knowledge.search("c", "g", "完全不同的问法", 20).isEmpty());
        }
        // 重启后保留删除清单；重建不能丢失旧向量清理任务。
        try (var restarted = new AiChatbotKnowledgeIndexService(documents, knowledge, graph, vectors)) {
            restarted.reconcile();
            assertTrue(records.isEmpty()); assertEquals(0, projections.get(graphNamespace(groupKey("c", "g"))).relationships().size());
            assertEquals(0, restarted.status().pendingScopes());
        }
    }
    @Test void projectionRespectsPublishedPropertyLimitsAndIncludesAliasesAndPredicates() {
        Entry entry = knowledge.save(new Save("", "c", "g", "任意虚构对象", "MEME", List.of("别称"), "含义", "解释".repeat(550), "", "语境".repeat(100), "ACTIVE", true, 0), "admin");
        var projection = projection(groupKey("c", "g"), List.of(entry));
        projection.nodes().forEach(node -> assertProperties(node.properties()));
        projection.relationships().forEach(edge -> assertProperties(edge.properties()));
        assertEquals("含义", projection.relationships().getFirst().properties().get("predicate"));
        assertEquals(List.of("别称"), projection.relationships().getFirst().properties().get("aliases"));
    }
    @Test void unavailableHostServicesKeepDocumentCrudAndKeywordRecallWorking() {
        Entry entry = add("g", "星港", "描述", "有效内容", "", "ACTIVE");
        var unavailable = ChatbotTestSupport.proxy(PluginSemanticMemoryService.class, (method, args) -> {
            if (method.equals("status")) return PluginSemanticMemoryStatus.unavailable("没有配置模型");
            throw new AssertionError("不可用时不能调用向量读写");
        });
        try (var index = new AiChatbotKnowledgeIndexService(documents, knowledge, PluginGraphService.unavailable(), unavailable)) {
            knowledge.configureIndexes(index); index.reconcile();
            assertFalse(index.status().graphAvailable()); assertFalse(index.status().vectorAvailable());
            assertEquals(1, index.status().pendingScopes()); assertFalse(index.status().error().isEmpty());
            assertEquals(entry.id(), knowledge.search("c", "g", "星港", 5).getFirst().id());
        }
    }
    private void assertProperties(Object value) {
        if (value instanceof Map<?, ?> map) map.values().forEach(this::assertProperties);
        else if (value instanceof List<?> list) list.forEach(this::assertProperties);
        else if (value instanceof String s) assertTrue(s.length() <= 128, s);
    }
}
