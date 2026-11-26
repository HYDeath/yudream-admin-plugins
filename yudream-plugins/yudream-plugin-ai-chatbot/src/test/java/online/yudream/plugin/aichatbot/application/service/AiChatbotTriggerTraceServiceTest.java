package online.yudream.plugin.aichatbot.application.service;

import online.yudream.plugin.aichatbot.application.dto.AiChatbotTriggerTrace.Summary;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotTriggerTraceServiceTest {
    @Test void persistsStructuredStagesAndPaginatesFilteredSummariesAcrossRestart() {
        var documents = new ChatbotTestSupport.Documents();
        var clock = new AtomicLong(1_800_000_000_000L);
        var traces = new AiChatbotTriggerTraceService(documents, clock::get);
        for (int i = 0; i < 12; i++) {
            var trace = traces.begin("374948069344681984", "group-" + i % 2, "CHAT", 3, "话题" + i, true);
            trace.traceId("trace-" + i);
            trace.event("decision", "继续旁听", Map.of("action", "LISTEN", "interested", 0.2));
            clock.incrementAndGet(); trace.finish("SKIPPED", "LISTEN_OR_LEAVE");
        }
        var restarted = new AiChatbotTriggerTraceService(documents, clock::get);
        var page = restarted.page("374948069344681984", "group-1", "CHAT", "SKIPPED", "", null, null, 2, 2);
        assertEquals(6, page.total()); assertEquals(2, page.items().size());
        assertEquals("话题7", page.items().getFirst().preview());
        var detail = restarted.detail(page.items().getFirst().id());
        assertEquals("trace-7", detail.summary().traceId());
        assertEquals("LISTEN", detail.stages().get(1).data().get("action"));
        assertEquals("374948069344681984", detail.summary().connectionId());
        assertEquals(1, restarted.page("", "", "", "", "trace-7", null, null, 1, 20).total());
        assertThrows(IllegalArgumentException.class, () -> restarted.page("", "", "", "", "", 2L, 1L, 1, 20));
        assertTrue(restarted.page("", "", "", "", "", null, null, Integer.MAX_VALUE, 100).items().isEmpty());
    }

    @Test void retainsOnlyTheNewestBoundedRecordsAndExpiresDetailsTogether() {
        var documents = new ChatbotTestSupport.Documents();
        var clock = new AtomicLong(1_800_000_000_000L);
        for (int i = 0; i < 2010; i++) {
            var summary = new Summary("id-" + i, "c", "g", "CHAT", "SKIPPED", "NO_REPLY", "", "", 1, 0,
                    clock.get() + i, clock.get() + i, 0, "");
            documents.save(AiChatbotTriggerTraceService.SUMMARIES, summary.id(), ChatbotTestSupport.JSON.convertValue(summary, Map.class));
            documents.save(AiChatbotTriggerTraceService.DETAILS, summary.id(), Map.of("summary", summary, "context", List.of(), "stages", List.of()));
        }
        var traces = new AiChatbotTriggerTraceService(documents, clock::get);
        traces.prune();
        assertEquals(2000, documents.count(AiChatbotTriggerTraceService.SUMMARIES));
        assertEquals(2000, documents.count(AiChatbotTriggerTraceService.DETAILS));
        assertThrows(IllegalArgumentException.class, () -> traces.detail("id-0"));
        clock.addAndGet(8 * 86_400_000L); traces.prune();
        assertEquals(0, documents.count(AiChatbotTriggerTraceService.SUMMARIES));
        assertEquals(0, documents.count(AiChatbotTriggerTraceService.DETAILS));
    }

    @Test void recordsDecisionFailureWithoutTreatingItAsModelSilenceAndRedactsSecrets() {
        var documents = new ChatbotTestSupport.Documents();
        var traces = new AiChatbotTriggerTraceService(documents);
        var trace = traces.begin("c", "g", "CHAT", 1, "你好", true);
        trace.event("decision_start", "接话判断", Map.of("provider", "jev", "apiKey", "never-store-this"));
        trace.failure(new IllegalStateException("HTTP 502 sk-1234567890123456789 Bearer private-credential"));
        trace.completeIfRunning();
        var row = traces.page("", "", "", "FAILED", "", null, null, 1, 10).items().getFirst();
        assertEquals("DECISION_ERROR", row.reason());
        String json = ChatbotTestSupport.JSON.valueToTree(traces.detail(row.id())).toString();
        assertTrue(json.contains("502"));
        assertFalse(json.contains("1234567890123456789")); assertFalse(json.contains("private-credential"));
        assertFalse(json.contains("never-store-this"));
    }

    @Test void sandboxNeverPersistsAndStorageFailureDoesNotAffectTheConversation() {
        var documents = new ChatbotTestSupport.Documents();
        var traces = new AiChatbotTriggerTraceService(documents);
        traces.begin("c", "g", "CHAT", 1, "测试", false).finish("SKIPPED", "NO_REPLY");
        assertEquals(0, documents.count(AiChatbotTriggerTraceService.SUMMARIES));
        var broken = ChatbotTestSupport.proxy(online.yudream.base.plugin.spi.system.storage.PluginDocumentStore.class,
                (method, arguments) -> { throw new IllegalStateException("storage unavailable"); });
        assertDoesNotThrow(() -> {
            var trace = new AiChatbotTriggerTraceService(broken).begin("c", "g", "CHAT", 1, "测试", true);
            trace.event("decision", "判断完成", Map.of()); trace.finish("SKIPPED", "NO_REPLY");
        });
    }

    @Test void stoppingThePluginClosesPendingRecordsAndLateCallbacksCannotRewriteTheOutcome() {
        var documents = new ChatbotTestSupport.Documents();
        var traces = new AiChatbotTriggerTraceService(documents);
        var trace = traces.begin("c", "g", "CHAT", 1, "测试", true);
        trace.event("agent_start", "等待模型", Map.of());
        traces.close();
        trace.failure(new IllegalStateException("late error"));
        var row = traces.page("", "", "", "", "", null, null, 1, 10).items().getFirst();
        assertEquals("PLUGIN_DISABLED", row.reason()); assertEquals("SKIPPED", row.outcome());
        traces.begin("c", "g", "CHAT", 1, "停用后", true);
        assertEquals(1, documents.count(AiChatbotTriggerTraceService.SUMMARIES));
    }

    @Test void marksAbandonedRunsInsteadOfShowingRunningForever() {
        var documents = new ChatbotTestSupport.Documents();
        var clock = new AtomicLong(1_800_000_000_000L);
        var traces = new AiChatbotTriggerTraceService(documents, clock::get);
        traces.begin("c", "g", "CHAT", 1, "测试", true);
        clock.addAndGet(1_800_001);
        traces.prune();
        var row = traces.page("", "", "", "FAILED", "", null, null, 1, 10).items().getFirst();
        assertEquals("RUN_INTERRUPTED", row.reason());
    }
}
