package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotHistoryTool;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class AiChatbotGroupContextServiceTest {
    @Test void cursorIsStableAcrossNewArrivalsAndBoundToTheTrustedGroupAndQuery() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.append(1, 20);
            var first = fixture.service.history("connection", "group", "", "", 8);
            String cursor = String.valueOf(first.get("nextCursor"));
            assertEquals(List.of("20", "19", "18", "17", "16", "15", "14", "13"), sequences(first));
            fixture.append(21, 25);
            var second = fixture.service.history("connection", "group", "", cursor, 8);
            assertEquals(List.of("12", "11", "10", "9", "8", "7", "6", "5"), sequences(second));
            assertEquals("20", second.get("snapshotSequence"));
            assertThrows(IllegalArgumentException.class, () -> fixture.service.history("connection", "other", "", cursor, 8));
            assertThrows(IllegalArgumentException.class, () -> fixture.service.history("other", "group", "", cursor, 8));
            assertThrows(IllegalArgumentException.class, () -> fixture.service.history("connection", "group", "different", cursor, 8));
            assertThrows(IllegalArgumentException.class, () -> fixture.service.history("connection", "group", "", "invalid", 8));
            assertTrue(sequences(fixture.service.history("connection", "other", "", "", 8)).isEmpty());
        }
    }

    @Test void keywordScanReturnsAContinuationEvenForAnEmptyPage() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.append(1, 180);
            var first = fixture.service.history("connection", "group", "正文1\"", "", 8);
            assertTrue(sequences(first).isEmpty());
            assertEquals(true, first.get("hasMore"));
            var next = fixture.service.history("connection", "group", "正文1\"", String.valueOf(first.get("nextCursor")), 8);
            assertEquals(List.of("1"), sequences(next));
            assertEquals(false, next.get("hasMore"));
        }
    }

    @Test void summaryIsAsyncIncrementalBoundedAndSurvivesRestartWithoutLosingNewArrivals() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.append(1, 44);
            await(() -> fixture.requests.size() == 1);
            assertTrue(fixture.service.summary("connection", "group").isEmpty());
            fixture.append(45, 50); // 模型仍未返回，后到消息继续存档。
            assertEquals("50", fixture.state().get("last"));
            var request = fixture.requests.getFirst();
            assertFalse(request.toolCallingEnabled());
            assertNull(request.executionContext());
            var input = ChatbotTestSupport.JSON.readTree(request.userPrompt());
            assertEquals(32, input.path("messages").size());
            assertEquals("32", input.path("messages").get(31).path("sequence").asText());
            fixture.answers.getFirst().complete(new PluginAiChatResponse("群友正在讨论空岛继承规则，尚待查证。", List.of()));
            await(() -> fixture.service.summary("connection", "group").contains("空岛继承"));
            assertEquals("32", fixture.state().get("watermark"));
            assertEquals("50", fixture.state().get("last"));
            assertTrue(fixture.service.summary("connection", "other").isEmpty());
            fixture.service.close();
            try (var restarted = fixture.restart()) {
                assertTrue(restarted.summary("connection", "group").contains("空岛继承"));
                assertEquals("50", sequences(restarted.history("connection", "group", "", "", 1)).getFirst());
            }
        }
    }

    @Test void failedSummaryKeepsOldTextAndWatermarkAndBackoffSurvivesRestart() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.append(1, 44);
            await(() -> fixture.answers.size() == 1);
            fixture.answers.getFirst().complete(new PluginAiChatResponse("旧摘要", List.of()));
            await(() -> "32".equals(fixture.state().get("watermark")));
            fixture.clock.addAndGet(300_001);
            fixture.append(45, 76);
            await(() -> fixture.answers.size() == 2);
            fixture.answers.get(1).completeExceptionally(new IllegalStateException("model unavailable"));
            await(() -> Long.parseLong(String.valueOf(fixture.state().get("retryAt"))) > fixture.clock.get());
            assertEquals("32", fixture.state().get("watermark"));
            assertTrue(fixture.service.summary("connection", "group").contains("旧摘要"));
            fixture.service.close();
            try (var restarted = fixture.restart()) {
                for (int i = 77; i <= 90; i++) restarted.append("connection", "group", "user", envelope(i));
                assertEquals(2, fixture.answers.size());
                assertTrue(restarted.summary("connection", "group").contains("旧摘要"));
            }
        }
    }

    @Test void closingCancelsPendingSummaryAndCannotWriteALateResult() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.append(1, 44);
            await(() -> fixture.answers.size() == 1);
            fixture.service.close();
            await(() -> fixture.answers.getFirst().isCancelled());
            assertFalse(fixture.answers.getFirst().complete(new PluginAiChatResponse("不应保存", List.of())));
            assertEquals("0", fixture.state().get("watermark"));
            assertTrue(fixture.service.summary("connection", "group").isEmpty());
        }
    }

    @Test void archiveHasAHardPageCapExpiresAndReportsPrunedCursors() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.append(1, 20);
            String cursor = String.valueOf(fixture.service.history("connection", "group", "", "", 8).get("nextCursor"));
            fixture.append(21, AiChatbotGroupContextService.MAX_MESSAGES + 32);
            assertEquals(32, fixture.documents.count(AiChatbotGroupContextService.PAGES));
            var expired = fixture.service.history("connection", "group", "", cursor, 8);
            assertEquals(true, expired.get("cursorExpired"));
            assertEquals(false, expired.get("hasMore"));
            fixture.clock.addAndGet(8 * 86_400_000L);
            fixture.service.prune();
            assertEquals(0, fixture.documents.count(AiChatbotGroupContextService.PAGES));
            assertTrue(sequences(fixture.service.history("connection", "group", "", "", 8)).isEmpty());
            fixture.append(2000, 2000);
            assertEquals(1, sequences(fixture.service.history("connection", "group", "", "", 8)).size());
        }
    }

    @Test void concurrentAppendsKeepUniqueSequencesAndBoundToolPayload() throws Exception {
        try (var fixture = new Fixture(); var writers = Executors.newFixedThreadPool(4)) {
            var tasks = new ArrayList<Future<?>>();
            for (int i = 1; i <= 100; i++) {
                int id = i;
                tasks.add(writers.submit(() -> fixture.service.append("connection", "group", "user", envelope(id))));
            }
            for (var task : tasks) task.get(3, TimeUnit.SECONDS);
            var found = new HashSet<String>(); String cursor = "";
            do {
                var page = fixture.service.history("connection", "group", "", cursor, 12);
                assertTrue(ChatbotTestSupport.JSON.writeValueAsString(page).length() < 11000);
                for (String sequence : sequences(page)) assertTrue(found.add(sequence));
                cursor = String.valueOf(page.get("nextCursor"));
            } while (!cursor.isBlank());
            assertEquals(100, found.size());
        }
    }

    @Test void historyToolRejectsSpoofedScopeAndMissingGrantAndDisabledGroup() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.append(1, 1);
            var tool = new AiChatbotHistoryTool(fixture.service);
            var execution = new PluginAiExecutionContext(null, "qq", "connection", "group", "message", "CHAT", "trace", List.of(), List.of(AiChatbotHistoryTool.NAME));
            assertNotNull(tool.execute(execution, new PluginAiToolCall(AiChatbotHistoryTool.NAME, Map.of())));
            assertThrows(IllegalArgumentException.class, () -> tool.execute(execution, new PluginAiToolCall(AiChatbotHistoryTool.NAME, Map.of("channelId", "other"))));
            assertThrows(IllegalArgumentException.class, () -> tool.execute(execution, new PluginAiToolCall(AiChatbotHistoryTool.NAME, Map.of("limit", 1.5))));
            assertThrows(IllegalArgumentException.class, () -> tool.execute(null, new PluginAiToolCall(AiChatbotHistoryTool.NAME, Map.of())));
            var denied = new PluginAiExecutionContext(null, "qq", "connection", "group", "message", "CHAT", "trace", List.of(), List.of());
            assertThrows(IllegalArgumentException.class, () -> tool.execute(denied, new PluginAiToolCall(AiChatbotHistoryTool.NAME, Map.of())));
            fixture.policies.save(ChatbotTestSupport.policy(Map.of("chatEnabled", false)));
            assertThrows(IllegalArgumentException.class, () -> tool.execute(execution, new PluginAiToolCall(AiChatbotHistoryTool.NAME, Map.of())));
        }
    }

    @Test void keywordNearTheEndOfALongOriginalRemainsVisibleInTheBoundedExcerpt() throws Exception {
        try (var fixture = new Fixture()) {
            String original = ChatbotTestSupport.JSON.writeValueAsString(Map.of("messageId", "long", "content", "普通内容".repeat(3000) + "继承比例是50%"));
            fixture.service.append("connection", "group", "user", original);
            var result = fixture.service.history("connection", "group", "继承比例", "", 8);
            var message = ChatbotTestSupport.JSON.valueToTree(result).path("items").get(0).path("message");
            assertTrue(message.path("content").asText().contains("继承比例是50%"));
            assertTrue(message.path("excerpt").asBoolean());
            assertTrue(message.path("truncated").asBoolean());
            assertTrue(Integer.parseInt(message.path("contentOffset").asText()) > 0);
            assertTrue(ChatbotTestSupport.JSON.writeValueAsString(result).length() < 11000);
        }
    }

    @Test void anOrphanPageAfterMetadataFailureCanBeRetriedAndPageBoundaryReplayIsDeduplicated() throws Exception {
        var documents = new ChatbotTestSupport.Documents();
        var failOnce = new java.util.concurrent.atomic.AtomicBoolean(true);
        var faulty = ChatbotTestSupport.proxy(online.yudream.base.plugin.spi.system.storage.PluginDocumentStore.class, (method, arguments) -> switch (method) {
            case "save" -> {
                if (AiChatbotGroupContextService.STATES.equals(arguments[0]) && failOnce.getAndSet(false)) throw new IllegalStateException("metadata save failed");
                yield documents.save((String) arguments[0], (String) arguments[1], (Map<String, Object>) arguments[2]);
            }
            case "findById" -> documents.findById((String) arguments[0], (String) arguments[1]);
            case "findAll" -> documents.findAll((String) arguments[0], (int) arguments[1], (int) arguments[2]);
            case "delete" -> { documents.delete((String) arguments[0], (String) arguments[1]); yield null; }
            default -> throw new AssertionError(method);
        });
        try (var service = new AiChatbotGroupContextService(faulty, ChatbotTestSupport.ai(), new AiChatbotPolicyService(documents))) {
            assertThrows(IllegalStateException.class, () -> service.append("connection", "group", "user", envelope(1)));
            assertEquals(1, documents.count(AiChatbotGroupContextService.PAGES));
            assertEquals(0, documents.count(AiChatbotGroupContextService.STATES));
            service.append("connection", "group", "user", envelope(1));
            assertEquals(List.of("1"), sequences(service.history("connection", "group", "", "", 8)));
            for (int i = 2; i <= 32; i++) service.append("connection", "group", "user", envelope(i));
            service.append("connection", "group", "user", envelope(32));
            assertEquals("32", documents.findAll(AiChatbotGroupContextService.STATES, 1, 10).getFirst().get("last"));
        }
    }

    private static String envelope(int id) { return "{\"messageId\":\"m" + id + "\",\"content\":\"正文" + id + "\"}"; }
    @SuppressWarnings("unchecked") private static List<String> sequences(Map<String, Object> page) {
        return ((List<Map<String, Object>>) page.get("items")).stream().map(row -> String.valueOf(row.get("sequence"))).toList();
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(condition.getAsBoolean(), "异步上下文任务未在测试期限内完成");
    }
    private static final class Fixture implements AutoCloseable {
        final ChatbotTestSupport.Documents documents = new ChatbotTestSupport.Documents();
        final AiChatbotPolicyService policies = new AiChatbotPolicyService(documents);
        final AtomicLong clock = new AtomicLong(1_800_000_000_000L);
        final List<PluginAiChatRequest> requests = new CopyOnWriteArrayList<>();
        final List<CompletableFuture<PluginAiChatResponse>> answers = new CopyOnWriteArrayList<>();
        final PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, arguments) -> {
            assertEquals("chat", method);
            var answer = new CompletableFuture<PluginAiChatResponse>();
            answers.add(answer); requests.add((PluginAiChatRequest) arguments[0]); return answer;
        });
        final AiChatbotGroupContextService service = restart();
        { policies.save(ChatbotTestSupport.policy(Map.of())); }
        AiChatbotGroupContextService restart() { return new AiChatbotGroupContextService(documents, ai, policies, clock::get); }
        void append(int from, int to) { for (int i = from; i <= to; i++) service.append("connection", "group", "user", envelope(i)); }
        Map<String, Object> state() { return documents.findAll(AiChatbotGroupContextService.STATES, 1, 100).getFirst(); }
        @Override public void close() { service.close(); }
    }
}
