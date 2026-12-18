package online.yudream.plugin.aichatbot.application.service;

import online.yudream.plugin.aichatbot.application.dto.AiChatbotMemoryProfile;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotProfileAutomationServiceTest {
    @Test void reachesProfilesBeyondOldTwoThousandLimit() throws Exception {
        var docs = new ChatbotTestSupport.Documents(); var profiles = new AiChatbotMemoryProfileService(docs); var policies = new AiChatbotPolicyService(docs);
        policies.save(ChatbotTestSupport.policy(Map.of()));
        for (int i = 1; i <= 2501; i++) profiles.observe("connection", "group", String.valueOf(i), "openid-" + i, "成员", "", "发言");
        var done = new CountDownLatch(1);
        var analysis = new AiChatbotProfileAnalysisService(profiles, policies, ChatbotTestSupport.ai()) {
            public long evidenceCount(AiChatbotMemoryProfile profile) { return profile.userId().equals("2501") ? 20 : 0; }
            public AiChatbotMemoryProfile analyze(String id) { done.countDown(); return profiles.get(id); }
        };
        try (var automation = new AiChatbotProfileAutomationService(profiles, policies, analysis, docs)) {
            for (int tick = 0; tick < 26; tick++) automation.tick();
            assertTrue(done.await(3, TimeUnit.SECONDS));
        }
    }
    @Test void failedAnalysisBacksOffPersistentlyAndExplicitZeroDisablesIt() throws Exception {
        var docs = new ChatbotTestSupport.Documents(); var profiles = new AiChatbotMemoryProfileService(docs); var policies = new AiChatbotPolicyService(docs);
        policies.save(ChatbotTestSupport.policy(Map.of()));
        profiles.observe("connection", "group", "1", "openid", "成员", "", "发言");
        var calls = new AtomicInteger(); var clock = new AtomicLong(System.currentTimeMillis());
        var analysis = new AiChatbotProfileAnalysisService(profiles, policies, ChatbotTestSupport.ai()) {
            public long evidenceCount(AiChatbotMemoryProfile profile) { return 20; }
            public AiChatbotMemoryProfile analyze(String id) { calls.incrementAndGet(); throw new IllegalStateException("模型暂不可用"); }
        };
        String id = "connection:group:1";
        try (var automation = new AiChatbotProfileAutomationService(profiles, policies, analysis, docs, clock::get)) {
            automation.tick(); await(() -> "FAILED".equals(automation.status(id).get("status")));
            assertEquals(1, calls.get());
            long next = ((Number) automation.status(id).get("nextAttemptAt")).longValue(); assertTrue(next > clock.get());
            automation.tick(); assertEquals(1, calls.get());
            clock.set(next + 1); automation.tick(); await(() -> calls.get() == 2 && ((Number) automation.status(id).get("failures")).intValue() == 2);
            policies.save(ChatbotTestSupport.policy(Map.of("profileAutoAnalysisIntervalMinutes", 0)));
            clock.addAndGet(3600_000); automation.tick(); assertEquals(2, calls.get());
            assertEquals("DISABLED", automation.status(id).get("status"));
            assertEquals(false, automation.status(id).get("enabled"));
        }
        // 新配置默认启用，但已存储的显式 0 仍保留。
        assertEquals(60, online.yudream.plugin.aichatbot.application.dto.AiChatbotGroupPolicy.defaults("other", "group").profileAutoAnalysisIntervalMinutes());
        assertEquals(0, new AiChatbotPolicyService(docs).get("connection", "group").profileAutoAnalysisIntervalMinutes());
    }
    @Test void closeInterruptsInProgressAnalysis() throws Exception {
        var docs = new ChatbotTestSupport.Documents(); var profiles = new AiChatbotMemoryProfileService(docs); var policies = new AiChatbotPolicyService(docs);
        policies.save(ChatbotTestSupport.policy(Map.of()));
        profiles.observe("connection", "group", "1", "openid", "成员", "", "发言");
        var started = new CountDownLatch(1); var interrupted = new CountDownLatch(1);
        var analysis = new AiChatbotProfileAnalysisService(profiles, policies, ChatbotTestSupport.ai()) {
            public long evidenceCount(AiChatbotMemoryProfile p) { return 20; }
            public AiChatbotMemoryProfile analyze(String id) {
                started.countDown();
                try { new CountDownLatch(1).await(); } catch (InterruptedException error) { interrupted.countDown(); Thread.currentThread().interrupt(); }
                throw new CancellationException();
            }
        };
        var automation = new AiChatbotProfileAutomationService(profiles, policies, analysis, docs);
        automation.tick(); assertTrue(started.await(2, TimeUnit.SECONDS)); automation.close();
        assertTrue(interrupted.await(2, TimeUnit.SECONDS));
        assertNotEquals("COMPLETED", docs.findById(AiChatbotProfileAutomationService.STATES, "connection:group:1").orElseThrow().get("status"));
    }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(10);
        assertTrue(condition.getAsBoolean());
    }
}
