package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.Evidence;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotKnowledgeExtractorTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TEXT = "赛博土豆就是卡顿的服务器";
    private static final String OUTPUT = """
            {"entries":[{"subject":"赛博土豆","kind":"MEME","aliases":["土豆"],"relation":"含义","content":"调侃卡顿的服务器","relatedSubject":"服务器","context":"本群游戏语境","confidence":0.95,"observation":false,"evidence":[{"id":"S1","quote":"赛博土豆就是卡顿的服务器"}]}]}
            """;
    private final ChatbotTestSupport.Documents documents = new ChatbotTestSupport.Documents();
    private final AiChatbotKnowledgeService knowledge = new AiChatbotKnowledgeService(documents);
    private final AtomicInteger calls = new AtomicInteger();
    private PluginAiService ai(String... outputs) { return ChatbotTestSupport.proxy(PluginAiService.class, (name, args) -> CompletableFuture.completedFuture(new PluginAiChatResponse(outputs[Math.min(calls.getAndIncrement(), outputs.length - 1)], List.of()))); }
    private List<Evidence> sources(String text) { return List.of(new Evidence("original-long-message-id", "未绑定QQ", text, "", 1)); }
    private String mixed(String rejectedField) throws Exception {
        ObjectNode root = (ObjectNode) JSON.readTree(OUTPUT);
        ObjectNode bad = root.path("entries").get(0).deepCopy();
        bad.put("subject", "另一条断言");
        if (rejectedField.equals("reference")) ((ObjectNode) bad.path("evidence").get(0)).put("id", "invented");
        else bad.put("kind", "UNKNOWN");
        ((ArrayNode) root.path("entries")).add(bad);
        return root.toString();
    }
    @Test void learnsFreeObjectsFromBoundEvidenceAndRejectsInventedReferences() {
        var extractor = new AiChatbotKnowledgeExtractor(ai(OUTPUT), knowledge, () -> true);
        assertEquals(1, extractor.extract("c", "g", sources(TEXT), "CHAT", "", ""));
        assertEquals("赛博土豆", knowledge.search("c", "g", "土豆", 3).getFirst().subject());
        var bad = new AiChatbotKnowledgeExtractor(ai(OUTPUT.replace("S1", "invented")), knowledge, () -> true);
        assertThrows(IllegalStateException.class, () -> bad.extract("c", "other", sources(TEXT), "CHAT", "", ""));
        assertEquals(0, knowledge.page("c", "other", "", "", "", 1, 20).total());
    }
    @Test void singleSourceExplicitWebFactsCanBeUsedWhileObservationsAndDisabledRunsRemainProtected() {
        var extractor = new AiChatbotKnowledgeExtractor(ai(OUTPUT), knowledge, () -> true);
        extractor.extract("", "", List.of(new Evidence("web-id", "网页解释", TEXT, "https://example.com/a", 1)), "WEB", "", "");
        var row = knowledge.page("", "", "", "", "", 1, 20).items().getFirst();
        assertEquals("ACTIVE", row.status()); assertEquals(.95, row.confidence());
        var observation = new AiChatbotKnowledgeExtractor(ai(OUTPUT.replace("\"observation\":false", "\"observation\":true")), knowledge, () -> true);
        observation.extract("c", "g", sources(TEXT), "CHAT", "", "");
        assertEquals("PENDING", knowledge.page("c", "g", "", "", "", 1, 20).items().getFirst().status());
        assertThrows(IllegalStateException.class, () -> extractor.extract("c", "disabled", sources(TEXT), "CHAT", "", "", () -> false));
        assertEquals(0, knowledge.page("c", "disabled", "", "", "", 1, 20).total());
    }
    @Test void compactBatchReferencesPreserveActualIdsAndWhitespaceOnlyDifferencesRecoverOriginalText() {
        String original = "赛博土豆就是\r\n  卡顿的服务器";
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (name, args) -> {
            var input = ((PluginAiChatRequest) args[0]).userPrompt();
            assertTrue(input.contains("\"id\":\"S1\"")); assertFalse(input.contains("original-long-message-id"));
            return CompletableFuture.completedFuture(new PluginAiChatResponse(OUTPUT, List.of()));
        });
        var extractor = new AiChatbotKnowledgeExtractor(ai, knowledge, () -> true);
        assertEquals(1, extractor.extract("c", "g", sources(original), "CHAT", "", ""));
        var evidence = knowledge.page("c", "g", "", "", "", 1, 20).items().getFirst().evidence().getFirst();
        assertEquals("original-long-message-id", evidence.id()); assertEquals(original, evidence.text());
    }
    @Test void oneCorrectionRepairsAnInvalidQuoteBeforeWriting() {
        var extractor = new AiChatbotKnowledgeExtractor(ai(OUTPUT.replace(TEXT, "模型改写了原文"), OUTPUT), knowledge, () -> true);
        var result = extractor.extractResult("c", "g", sources(TEXT), "CHAT", "", "", () -> true);
        assertEquals(new AiChatbotKnowledgeExtractor.Result(1, 0, 1), result); assertEquals(2, calls.get());
    }
    @Test void invalidReferencesAndFieldsAreIsolatedWhileValidClaimsAreKept() throws Exception {
        for (String field : List.of("reference", "kind")) {
            calls.set(0);
            String mixed = mixed(field);
            String rejected = "{\"entries\":[" + JSON.readTree(mixed).path("entries").get(1) + "]}";
            var extractor = new AiChatbotKnowledgeExtractor(ai(mixed, rejected), knowledge, () -> true);
            var result = extractor.extractResult("c", field, sources(TEXT), "CHAT", "", "", () -> true);
            assertEquals(new AiChatbotKnowledgeExtractor.Result(1, 1, 1), result); assertEquals(2, calls.get());
            assertEquals(1, knowledge.page("c", field, "", "", "", 1, 20).total());
        }
    }
    @Test void unsuccessfulCorrectionCannotLeaveEarlierClaimsPartiallyWritten() throws Exception {
        String output = mixed("reference");
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (name, args) -> {
            if (calls.incrementAndGet() == 2) return CompletableFuture.failedFuture(new IllegalStateException("系统服务暂时不可用"));
            return CompletableFuture.completedFuture(new PluginAiChatResponse(output, List.of()));
        });
        var extractor = new AiChatbotKnowledgeExtractor(ai, knowledge, () -> true);
        assertThrows(IllegalStateException.class, () -> extractor.extract("c", "g", sources(TEXT), "CHAT", "", ""));
        assertEquals(0, knowledge.page("c", "g", "", "", "", 1, 20).total());
    }
    @Test void droppingAllUnsupportedClaimsStillReportsFailureRatherThanAcknowledgingTheBatch() {
        var extractor = new AiChatbotKnowledgeExtractor(ai(OUTPUT.replace("S1", "other-batch"), "{\"entries\":[]}"), knowledge, () -> true);
        var error = assertThrows(IllegalStateException.class, () -> extractor.extract("c", "g", sources(TEXT), "CHAT", "", ""));
        assertTrue(error.getMessage().contains("已保留")); assertEquals(2, calls.get());
        assertEquals(0, knowledge.page("c", "g", "", "", "", 1, 20).total());
    }
    @Test void paraphrasesChangedNumbersAndPunctuationRemainRejected() {
        for (String original : List.of("赛博土豆是卡顿的服务器", "赛博土豆就是卡顿的服务器2", "赛博土豆就是卡顿，的服务器")) {
            String quote = original.endsWith("2") ? TEXT + "3" : TEXT;
            var extractor = new AiChatbotKnowledgeExtractor(ai(OUTPUT.replace(TEXT, quote)), knowledge, () -> true);
            assertThrows(IllegalStateException.class, () -> extractor.extract("c", "g", sources(original), "CHAT", "", ""));
        }
        assertEquals(0, knowledge.page("c", "g", "", "", "", 1, 20).total());
    }
    @Test void genuineEmptyExtractionDoesNotRequestCorrection() {
        var extractor = new AiChatbotKnowledgeExtractor(ai("{\"entries\":[]}"), knowledge, () -> true);
        assertEquals(0, extractor.extract("c", "g", sources(TEXT), "CHAT", "", "")); assertEquals(1, calls.get());
    }
}
