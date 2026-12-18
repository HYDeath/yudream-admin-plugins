package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.*;
import online.yudream.plugin.aichatbot.infrastructure.knowledge.AiChatbotKnowledgeWebClient;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotKnowledgeAutomationTest {
    @Test void turningChatOffKeepsScheduledKnowledgeExtractionRunning() throws Exception {
        var documents = new ChatbotTestSupport.Documents();
        var knowledge = new AiChatbotKnowledgeService(documents);
        var policies = new AiChatbotPolicyService(documents);
        policies.save(ChatbotTestSupport.policy(Map.of("chatEnabled", false)));
        knowledge.settings(new GroupSettings("connection", "group", true, true, 10, 1, 8));
        var calls = new AtomicInteger();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(new PluginAiChatResponse("{\"entries\":[]}", List.of()));
        });
        try (var web = new AiChatbotKnowledgeWebClient();
             var automation = new AiChatbotKnowledgeAutomation(documents, knowledge, policies, ai, web)) {
            automation.trendSettings(new TrendSettings(false, List.of(), 6, 20, false, "", "", ""));
            automation.observe("connection", "group", "unbound", "m1", "今天讨论服务器的配置");
            automation.tick(); await(automation, "connection", "group");
            assertEquals(1, calls.get());
            assertEquals(1, automation.status("connection", "group").processed());
            assertEquals(0, automation.status("connection", "group").pending());
            assertEquals("", automation.status("connection", "group").error());
        }
    }

    @Test void partiallyRejectedClaimsDoNotBlockValidMemoryAndTheirCountSurvivesRestart() throws Exception {
        var documents = new ChatbotTestSupport.Documents(); var knowledge = new AiChatbotKnowledgeService(documents);
        String row = """
                {"subject":"土豆","kind":"MEME","aliases":[],"relation":"含义","content":"群内用来调侃卡顿的服务器","relatedSubject":"","context":"本群","confidence":0.95,"observation":false,"evidence":[{"id":"S1","quote":"土豆就是我们卡顿的服务器"}]}
                """.strip();
        String bad = row.replace("\"subject\":\"土豆\"", "\"subject\":\"未证实的断言\"").replace("\"id\":\"S1\"", "\"id\":\"invented\"");
        var calls = new AtomicInteger();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> CompletableFuture.completedFuture(new PluginAiChatResponse(
                "{\"entries\":[" + (calls.incrementAndGet() == 1 ? row + "," + bad : bad) + "]}", List.of())));
        try (var web = new AiChatbotKnowledgeWebClient()) {
            try (var first = new AiChatbotKnowledgeAutomation(documents, knowledge, new AiChatbotPolicyService(documents), ai, web)) {
                first.observe("c", "g", "未绑定群友", "m1", "土豆就是我们卡顿的服务器");
                first.extractNow("c", "g"); await(first, "c", "g");
                var status = first.status("c", "g");
                assertEquals("", status.error()); assertEquals(0, status.pending());
                assertEquals(1, status.processed()); assertEquals(1, status.lastLearned()); assertEquals(1, status.lastRejected());
                assertEquals(1, knowledge.search("c", "g", "土豆", 5).size());
            }
            try (var restarted = new AiChatbotKnowledgeAutomation(documents, knowledge, new AiChatbotPolicyService(documents), ai, web)) {
                assertEquals(1, restarted.status("c", "g").lastRejected()); assertEquals(2, calls.get());
            }
        }
    }
    @Test void existingSupportedWebFactDoesNotCreateAnExtraPendingPlaceholderOrInflateLearnedCount() throws Exception {
        var documents = new ChatbotTestSupport.Documents(); var knowledge = new AiChatbotKnowledgeService(documents);
        knowledge.remember("", "", "赛博土豆", "MEME", List.of(), "含义", "调侃卡顿的服务器", "", "网络用语", "WEB",
                List.of(new Evidence("original", "weibo", "赛博土豆就是卡顿的服务器", "https://weibo.com/", 1)), .95, false);
        var calls = new AtomicInteger();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> CompletableFuture.completedFuture(new PluginAiChatResponse(
                calls.incrementAndGet() == 1 ? "{\"indices\":[0]}" : """
                {"entries":[{"subject":"赛博土豆","kind":"MEME","aliases":[],"relation":"含义","content":"调侃卡顿的服务器","relatedSubject":"","context":"网络用语","confidence":0.95,"observation":false,"evidence":[{"id":"S1","quote":"赛博土豆就是卡顿的服务器"}]}]}
                """, List.of())));
        try (var web = new AiChatbotKnowledgeWebClient((url, headers) -> new AiChatbotKnowledgeWebClient.Response(200, Map.of(),
                "{\"data\":{\"realtime\":[{\"word\":\"赛博土豆就是卡顿的服务器\"}]}}".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
             var automation = new AiChatbotKnowledgeAutomation(documents, knowledge, new AiChatbotPolicyService(documents), ai, web)) {
            automation.trendSettings(new TrendSettings(true, List.of("weibo"), 6, 20, false, "", "", ""));
            automation.collectNow(); await(automation, "", "");
            assertEquals("", automation.status("", "").error());
            assertEquals(1, automation.status("", "").processed()); assertEquals(0, automation.status("", "").lastLearned());
            assertEquals(1, knowledge.page("", "", "", "", "", 1, 20).total());
            assertEquals(0, knowledge.page("", "", "", "", "PENDING", 1, 20).total());
        }
    }
    @Test void failedMessagesAndRetryDeadlineSurviveRestartAndRecoverIntoRealMemory() throws Exception {
        var documents = new ChatbotTestSupport.Documents(); var knowledge = new AiChatbotKnowledgeService(documents);
        var policies = new AiChatbotPolicyService(documents); var calls = new AtomicInteger(); var healthy = new AtomicBoolean();
        policies.save(ChatbotTestSupport.policy(Map.of("connectionId", "c", "channelId", "g")));
        knowledge.settings(new GroupSettings("c", "g", true, true, 10, 1, 8));
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            calls.incrementAndGet();
            if (!healthy.get()) return CompletableFuture.failedFuture(new CompletionException(new IllegalStateException("今日 AI token 额度已用完，请明日再试或联系管理员调整额度")));
            return CompletableFuture.completedFuture(new PluginAiChatResponse("""
                    {"entries":[{"subject":"土豆","kind":"MEME","aliases":[],"relation":"含义","content":"群内用来调侃卡顿的服务器","relatedSubject":"","context":"本群","confidence":0.95,"observation":false,"evidence":[{"id":"S1","quote":"土豆就是我们卡顿的服务器"}]}]}
                    """, List.of()));
        });
        try (var web = new AiChatbotKnowledgeWebClient()) {
            try (var first = new AiChatbotKnowledgeAutomation(documents, knowledge, policies, ai, web)) {
                first.trendSettings(new TrendSettings(false, List.of(), 6, 20, false, "", "", ""));
                first.observe("c", "g", "未绑定群友", "m1", "土豆就是我们卡顿的服务器");
                first.extractNow("c", "g"); await(first, "c", "g");
                var failed = first.status("c", "g");
                assertEquals(1, failed.pending()); assertEquals(0, failed.processed());
                assertEquals("今日 AI token 额度已用完，请明日再试或联系管理员调整额度", failed.error());
                assertEquals(1, failed.consecutiveFailures()); assertTrue(failed.nextRetryAt() > System.currentTimeMillis() + 50_000);
            }
            try (var restarted = new AiChatbotKnowledgeAutomation(documents, knowledge, policies, ai, web)) {
                restarted.tick(); assertEquals(1, calls.get()); assertEquals(1, restarted.status("c", "g").pending());
                String key = AiChatbotKnowledgeService.groupKey("c", "g");
                var state = new LinkedHashMap<>(documents.findById("knowledge-job", key).orElseThrow());
                state.put("nextRetryAt", System.currentTimeMillis() - 1); documents.save("knowledge-job", key, state);
                healthy.set(true); restarted.tick(); await(restarted, "c", "g");
                var recovered = restarted.status("c", "g");
                assertEquals(2, calls.get()); assertEquals(0, recovered.pending()); assertEquals(1, recovered.processed());
                assertEquals(1, recovered.lastLearned()); assertEquals("", recovered.error());
                assertEquals(0, recovered.consecutiveFailures()); assertEquals(0, recovered.nextRetryAt());
                assertEquals("土豆", knowledge.search("c", "g", "土豆", 3).getFirst().subject());
                assertEquals(0, knowledge.page("c", "other", "", "", "", 1, 20).total());
            }
        }
    }
    @Test void manualRetryBypassesBackoffAndBothSyncAndAsyncFailuresRemainReadable() throws Exception {
        var documents = new ChatbotTestSupport.Documents(); var knowledge = new AiChatbotKnowledgeService(documents); var calls = new AtomicInteger();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            if (calls.incrementAndGet() == 1) throw new IllegalArgumentException("系统任务暂时不可用");
            if (calls.get() == 2) return CompletableFuture.failedFuture(new IllegalArgumentException("系统任务暂时不可用"));
            return CompletableFuture.completedFuture(new PluginAiChatResponse("{\"entries\":[]}", List.of()));
        });
        try (var web = new AiChatbotKnowledgeWebClient(); var automation = new AiChatbotKnowledgeAutomation(documents, knowledge, new AiChatbotPolicyService(documents), ai, web)) {
            automation.observe("c", "g", "qq", "m", "待整理消息");
            automation.extractNow("c", "g"); await(automation, "c", "g");
            assertEquals("系统任务暂时不可用", automation.status("c", "g").error());
            automation.extractNow("c", "g"); await(automation, "c", "g");
            assertEquals(2, automation.status("c", "g").consecutiveFailures());
            assertTrue(automation.status("c", "g").nextRetryAt() > System.currentTimeMillis() + 110_000);
            assertEquals(1, automation.status("c", "g").pending());
            automation.extractNow("c", "g"); await(automation, "c", "g");
            assertEquals(3, calls.get()); assertEquals(0, automation.status("c", "g").pending());
            assertEquals(1, automation.status("c", "g").processed()); assertEquals(0, automation.status("c", "g").lastLearned());
            assertEquals(0, automation.status("c", "g").nextRetryAt());
        }
    }
    @Test void savedTrendSettingsSurviveDocumentMetadataAndRestart() {
        var documents = new ChatbotTestSupport.Documents(); var knowledge = new AiChatbotKnowledgeService(documents);
        var policies = new AiChatbotPolicyService(documents);
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> { throw new AssertionError("关闭采集时不应调用 AI"); });
        var expected = new TrendSettings(false, List.of("bilibili"), 12, 3, false, "", "provider", "model");
        try (var web = new AiChatbotKnowledgeWebClient()) {
            try (var first = new AiChatbotKnowledgeAutomation(documents, knowledge, policies, ai, web)) {
                assertEquals(TrendSettings.defaults(), first.trendSettings());
                assertEquals(expected, first.trendSettings(expected));
                assertEquals("settings", documents.findById("knowledge-trends", "settings").orElseThrow().get("id"));
                assertEquals(expected, first.trendSettings());
            }
            try (var restarted = new AiChatbotKnowledgeAutomation(documents, knowledge, policies, ai, web)) {
                assertEquals(expected, restarted.trendSettings());
                restarted.tick();
                assertFalse(restarted.status("", "").running());
                assertEquals("settings", documents.findById("knowledge-trends", "settings").orElseThrow().get("id"));
            }
        }
    }
    @Test void preservesMessagesAcrossRestartAndAcknowledgesOnlyTheProcessedBatch() throws Exception {
        var documents = new ChatbotTestSupport.Documents(); var knowledge = new AiChatbotKnowledgeService(documents);
        var policies = new AiChatbotPolicyService(documents); var current = new AtomicReference<AiChatbotKnowledgeAutomation>();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            var request = (PluginAiChatRequest) args[0];
            assertTrue(request.userPrompt().contains("未绑定QQ"));
            current.get().observe("c", "g", "另一个QQ", "m2", "整理期间新到的消息");
            return CompletableFuture.completedFuture(new PluginAiChatResponse("{\"entries\":[]}", List.of()));
        });
        try (var web = new AiChatbotKnowledgeWebClient()) {
            var first = new AiChatbotKnowledgeAutomation(documents, knowledge, policies, ai, web);
            first.observe("c", "g", "未绑定QQ", "m1", "本群的新梗"); first.close();
            try (var second = new AiChatbotKnowledgeAutomation(documents, knowledge, policies, ai, web)) {
                current.set(second); assertEquals(1, second.status("c", "g").pending());
                second.extractNow("c", "g"); await(second, "c", "g");
                assertEquals(1, second.status("c", "g").pending()); assertEquals(1, second.status("c", "g").processed());
                assertEquals("", second.status("c", "g").error());
            }
        }
    }
    @Test void malformedAiResultRetainsPendingMessagesAndClosingStopsWrites() throws Exception {
        var documents = new ChatbotTestSupport.Documents(); var knowledge = new AiChatbotKnowledgeService(documents);
        var future = new CompletableFuture<PluginAiChatResponse>(); var started = new CountDownLatch(1);
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> { started.countDown(); return future; });
        try (var web = new AiChatbotKnowledgeWebClient()) {
            var automation = new AiChatbotKnowledgeAutomation(documents, knowledge, new AiChatbotPolicyService(documents), ai, web);
            automation.observe("c", "g", "qq", "m", "一条消息"); automation.extractNow("c", "g");
            assertTrue(started.await(2, TimeUnit.SECONDS)); automation.close();
            future.complete(new PluginAiChatResponse("{\"entries\":[]}", List.of()));
            assertEquals(1, automation.status("c", "g").pending());
            assertEquals(0, automation.status("c", "g").processed());
        }
        PluginAiService bad = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> CompletableFuture.completedFuture(new PluginAiChatResponse("oops", List.of())));
        try (var web = new AiChatbotKnowledgeWebClient(); var automation = new AiChatbotKnowledgeAutomation(documents, knowledge, new AiChatbotPolicyService(documents), bad, web)) {
            automation.extractNow("c", "g"); await(automation, "c", "g");
            assertEquals(1, automation.status("c", "g").pending()); assertFalse(automation.status("c", "g").error().isBlank());
        }
    }
    @Test void boundedInboxReportsOverflowAndDisabledGroupsDoNotRecord() {
        var documents = new ChatbotTestSupport.Documents(); var knowledge = new AiChatbotKnowledgeService(documents);
        try (var web = new AiChatbotKnowledgeWebClient(); var automation = new AiChatbotKnowledgeAutomation(documents, knowledge, new AiChatbotPolicyService(documents), ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> { throw new AssertionError("不应调用 AI"); }), web)) {
            for (int i = 0; i < 503; i++) automation.observe("c", "g", "qq", "m" + i, "发言" + i);
            assertEquals(500, automation.status("c", "g").pending()); assertEquals(3, automation.status("c", "g").dropped());
            knowledge.settings(new GroupSettings("c", "g", false, true, 10, 40, 8));
            automation.observe("c", "g", "qq", "new", "停用后的发言");
            assertEquals(500, automation.status("c", "g").pending());
        }
    }
    private void await(AiChatbotKnowledgeAutomation automation, String connection, String channel) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (automation.status(connection, channel).running() && System.nanoTime() < until) Thread.sleep(10);
        assertFalse(automation.status(connection, channel).running());
    }
}
