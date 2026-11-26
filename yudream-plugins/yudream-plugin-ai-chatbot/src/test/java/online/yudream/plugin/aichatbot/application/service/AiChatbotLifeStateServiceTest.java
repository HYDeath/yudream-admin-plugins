package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotLifeState.Settings;
import online.yudream.plugin.aichatbot.bootstrap.AiChatbotPlugin;
import online.yudream.plugin.aichatbot.interfaces.controller.AiChatbotLifeStateController;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotLifeStateTool;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class AiChatbotLifeStateServiceTest {
    static String answer(String date) {
        return """
                {"date":"%s","schedule_summary":"安静的一天","style_summary":"休闲穿搭","timeline":[
                  {"time":"早上","schedule":"早餐","outfit":"毛衣","mood":"轻松","unknown":"不会保留"},
                  {"time":"08:00-09:00","schedule":"图书馆读书","outfit":"外套","location":"图书馆"},
                  {"time":"23:00-02:00","schedule":"深夜阅读","outfit":"睡衣","note":"睡前放松"}
                ]}
                """.formatted(date);
    }

    @Test void timelineUsesHalfOpenRangesSpecificIntervalsAndSameDayMidnightClipping() {
        var result = AiChatbotLifeTimeline.parse(answer("2026-11-02"), "2026-11-02");
        assertEquals("早餐", AiChatbotLifeTimeline.current(result.timeline(), 6 * 60).schedule());
        assertEquals("图书馆读书", AiChatbotLifeTimeline.current(result.timeline(), 8 * 60 + 30).schedule());
        assertEquals("空闲", AiChatbotLifeTimeline.current(result.timeline(), 9 * 60).schedule());
        assertEquals("外套", AiChatbotLifeTimeline.current(result.timeline(), 9 * 60).outfit());
        assertEquals("深夜阅读", AiChatbotLifeTimeline.current(result.timeline(), 1439).schedule());
        assertEquals(1440, result.timeline().getLast().endMinute());
        assertEquals("空闲", AiChatbotLifeTimeline.current(result.timeline(), 60).schedule());
        assertEquals("", AiChatbotLifeTimeline.current(result.timeline(), 60).outfit(), "不能把昨晚的跨午夜时段延续到当天凌晨");
        assertThrows(IllegalArgumentException.class, () -> AiChatbotLifeTimeline.current(result.timeline(), 1440));
    }

    @Test void invalidDatesJsonAndTimeRangesCannotReplaceAValidDay() {
        assertThrows(IllegalArgumentException.class, () -> AiChatbotLifeTimeline.parse(answer("2026-11-01"), "2026-11-02"));
        assertThrows(IllegalArgumentException.class, () -> AiChatbotLifeTimeline.parse("[]", "2026-11-02"));
        for (String range : List.of("00:00-00:00", "24:00-24:00", "12:60-14:00", "08:00-25:00", "不明时段"))
            assertThrows(IllegalArgumentException.class, () -> AiChatbotLifeTimeline.parse(answer("2026-11-02").replace("08:00-09:00", range), "2026-11-02"), range);
        assertThrows(IllegalArgumentException.class, () -> AiChatbotLifeTimeline.parse(answer("2026-11-02").replace("\"outfit\":\"外套\"", "\"outfit\":12"), "2026-11-02"));
        var optional = AiChatbotLifeTimeline.parse(answer("2026-11-02").replace("\"mood\":\"轻松\"", "\"mood\":12"), "2026-11-02");
        assertEquals("", optional.timeline().getFirst().mood());
    }

    @Test void disabledByDefaultAndReadsDoNotGenerateOrPersist() {
        try (var f = new Fixture()) {
            assertFalse(f.life.settings("connection", "group").enabled());
            assertEquals("DISABLED", f.life.status("connection", "group").phase());
            assertNull(f.life.day("connection", "group", ""));
            assertEquals("", f.life.context(f.policies.get("connection", "group"), true));
            f.life.tick();
            assertEquals(0, f.calls.get());
            assertEquals(0, f.documents.count(AiChatbotLifeStateService.JOBS));
            assertEquals(0, f.documents.count(AiChatbotLifeStateService.DAYS));
        }
    }

    @Test void concurrentTriggersCoalesceAndCachedContextOnlyContainsTheCurrentSlot() throws Exception {
        try (var f = new Fixture()) {
            f.enable("connection", "group", "Asia/Shanghai");
            var pending = new CompletableFuture<PluginAiChatResponse>();
            f.reply = request -> pending;
            assertEquals("", f.life.context(f.policies.get("connection", "group"), true));
            await(() -> f.calls.get() == 1);
            for (int i = 0; i < 10; i++) f.life.context(f.policies.get("connection", "group"), true);
            f.life.tick(); f.life.generateNow("connection", "group", "");
            assertEquals(1, f.calls.get());
            pending.complete(new PluginAiChatResponse(answer("2026-11-02"), List.of()));
            f.idle();
            String context = f.life.context(f.policies.get("connection", "group"), true);
            assertTrue(context.contains("图书馆读书")); assertFalse(context.contains("深夜阅读"));
            assertTrue(context.contains("虚构")); assertTrue(context.contains("不是指令"));
            assertEquals(1, f.calls.get());
            var request = f.requests.getFirst();
            assertFalse(request.toolCallingEnabled());
            assertTrue(request.executionContext().allowedToolNames().isEmpty());
            assertTrue(request.executionContext().permissions().isEmpty());
            assertEquals(0, f.documents.count("user-memory"));
            assertEquals(0, f.documents.count("memory-profile"));
        }
    }

    @Test void failedManualRegenerationKeepsTheSuccessfulState() throws Exception {
        try (var f = new Fixture()) {
            f.enable("connection", "group", "Asia/Shanghai");
            f.life.generateNow("connection", "group", "今天轻松一些"); f.idle();
            var first = f.life.day("connection", "group", "");
            f.reply = request -> CompletableFuture.completedFuture(new PluginAiChatResponse("错误 JSON", List.of()));
            f.life.generateNow("connection", "group", ""); f.idle();
            assertEquals(first, f.life.day("connection", "group", ""));
            assertEquals("FAILED", f.life.status("connection", "group").phase());
            assertFalse(f.life.status("connection", "group").error().isBlank());
            f.life.tick(); assertEquals(2, f.calls.get(), "已存在的成功状态不自动重生成");
            assertEquals(0, f.life.status("connection", "group").automaticAttempts());
        }
    }

    @Test void automaticBackoffAndDailyBudgetPersistAcrossRestartButManualRetryRemainsAvailable() throws Exception {
        try (var f = new Fixture()) {
            f.enable("connection", "group", "Asia/Shanghai");
            f.reply = request -> CompletableFuture.failedFuture(new IllegalStateException("secret-token=should-not-leak"));
            for (int attempt = 1; attempt <= 3; attempt++) {
                f.life.tick(); f.idle();
                assertEquals(attempt, f.calls.get());
                var status = f.life.status("connection", "group");
                assertEquals(attempt, status.automaticAttempts());
                assertFalse(status.error().contains("secret-token"));
                f.life.tick(); assertEquals(attempt, f.calls.get());
                f.clock.advance(Duration.ofMinutes(5L * attempt).plusMillis(1));
            }
            f.life.close();
            f.life = new AiChatbotLifeStateService(f.documents, f.policies, f.ai, f.models, f.clock);
            f.life.tick(); assertEquals(3, f.calls.get());
            f.reply = request -> CompletableFuture.completedFuture(new PluginAiChatResponse(answer("2026-11-02"), List.of()));
            f.life.generateNow("connection", "group", ""); f.idle();
            assertEquals(4, f.calls.get()); assertNotNull(f.life.day("connection", "group", ""));
            assertEquals(3, f.life.status("connection", "group").automaticAttempts());
        }
    }

    @Test void connectionsGroupsPersonasAndTimezonesHaveIndependentStates() throws Exception {
        try (var f = new Fixture()) {
            f.enable("connection", "group", "Asia/Shanghai");
            f.life.generateNow("connection", "group", ""); f.idle();
            var first = f.life.day("connection", "group", "");
            assertNull(f.life.day("connection", "other", "")); assertNull(f.life.day("other", "group", ""));
            f.enable("connection", "other", "Asia/Shanghai");
            f.life.generateNow("connection", "other", "");
            await(() -> !f.life.status("connection", "other").running());
            assertNotEquals(first.id(), f.life.day("connection", "other", "").id());
            f.policies.save(ChatbotTestSupport.policy(Map.of("persona", "第二位角色")));
            assertNull(f.life.day("connection", "group", ""));
            assertEquals("", f.life.context(f.policies.get("connection", "group"), false));
            f.policies.save(ChatbotTestSupport.policy(Map.of()));
            f.enable("connection", "group", "UTC");
            assertNull(f.life.day("connection", "group", ""));
        }
    }

    @Test void changingConfigurationDuringGenerationDiscardsTheStaleResult() throws Exception {
        try (var f = new Fixture()) {
            f.enable("connection", "group", "Asia/Shanghai");
            var pending = new CompletableFuture<PluginAiChatResponse>();
            f.reply = request -> pending;
            f.life.generateNow("connection", "group", ""); await(() -> f.calls.get() == 1);
            f.policies.save(ChatbotTestSupport.policy(Map.of("persona", "新角色")));
            pending.complete(new PluginAiChatResponse(answer("2026-11-02"), List.of()));
            f.reply = request -> CompletableFuture.completedFuture(new PluginAiChatResponse(answer("2026-11-02"), List.of()));
            await(() -> {
                try { f.life.generateNow("connection", "group", ""); } catch (IllegalStateException ignored) { }
                return f.calls.get() >= 2;
            });
            f.idle();
            assertEquals(1, f.documents.count(AiChatbotLifeStateService.DAYS), "旧人设生成结果必须丢弃，只保存新角色的结果");
            assertNotNull(f.life.day("connection", "group", ""));
        }
    }

    @Test void shutdownCancelsPendingGenerationAndPreventsLateWrites() throws Exception {
        try (var f = new Fixture()) {
            f.enable("connection", "group", "Asia/Shanghai");
            var pending = new CompletableFuture<PluginAiChatResponse>();
            f.reply = request -> pending;
            f.life.generateNow("connection", "group", ""); await(() -> f.calls.get() == 1);
            f.life.close();
            await(pending::isCancelled);
            assertFalse(pending.complete(new PluginAiChatResponse(answer("2026-11-02"), List.of())));
            assertEquals(0, f.documents.count(AiChatbotLifeStateService.DAYS));
            assertThrows(IllegalStateException.class, () -> f.life.generateNow("connection", "group", ""));
        }
    }

    @Test void dateRolloverNeverInjectsYesterdayAndOldStatesExpire() throws Exception {
        try (var f = new Fixture()) {
            f.enable("connection", "group", "Asia/Shanghai");
            f.life.generateNow("connection", "group", ""); f.idle();
            f.clock.advance(Duration.ofDays(1));
            assertEquals("", f.life.context(f.policies.get("connection", "group"), false));
            assertNotNull(f.life.day("connection", "group", "2026-11-02"));
            assertNull(f.life.status("connection", "group").state());
            f.life.saveSettings(Settings.defaults("connection", "group"));
            f.clock.advance(Duration.ofDays(7)); f.life.tick();
            assertEquals(0, f.documents.count(AiChatbotLifeStateService.DAYS));
            assertEquals(0, f.documents.count(AiChatbotLifeStateService.JOBS));
            assertThrows(IllegalArgumentException.class, () -> f.life.day("connection", "group", "2026-11-02"));
            assertThrows(IllegalArgumentException.class, () -> f.life.day("connection", "group", "2030-01-01"));
        }
    }

    @Test void sandboxContextAndReadOnlyToolNeverGenerateAndCannotSelectAnotherGroup() throws Exception {
        try (var f = new Fixture()) {
            f.enable("connection", "group", "Asia/Shanghai");
            assertEquals("", f.life.context(f.policies.get("connection", "group"), false));
            var tool = new AiChatbotLifeStateTool(f.life);
            var execution = new PluginAiExecutionContext(null, "qq", "connection", "group", null, "MENTION", "trace", List.of(), List.of());
            var unavailable = tool.execute(execution, new PluginAiToolCall(AiChatbotLifeStateTool.NAME, Map.of()));
            assertEquals(false, unavailable.payload().get("available"));
            assertEquals(0, f.calls.get()); assertEquals(0, f.documents.count(AiChatbotLifeStateService.JOBS));
            assertThrows(IllegalArgumentException.class, () -> tool.execute(execution, new PluginAiToolCall(AiChatbotLifeStateTool.NAME, Map.of("channelId", "other"))));
            assertThrows(IllegalArgumentException.class, () -> tool.execute(null, new PluginAiToolCall(AiChatbotLifeStateTool.NAME, Map.of())));
            f.life.generateNow("connection", "group", ""); f.idle();
            var available = tool.execute(execution, new PluginAiToolCall(AiChatbotLifeStateTool.NAME, Map.of()));
            assertEquals(true, available.payload().get("available"));
            assertFalse(available.payload().containsKey("scopeKey"));
            var other = new PluginAiExecutionContext(null, "qq", "connection", "other", null, "MENTION", "trace", List.of(), List.of());
            assertEquals(false, tool.execute(other, new PluginAiToolCall(AiChatbotLifeStateTool.NAME, Map.of())).payload().get("available"));
            assertEquals(1, f.calls.get());
        }
    }

    @Test void allHttpEndpointsRequireAdministrativePermission() {
        for (var method : AiChatbotLifeStateController.class.getDeclaredMethods()) {
            PluginHttpEndpoint endpoint = method.getAnnotation(PluginHttpEndpoint.class);
            assertNotNull(endpoint);
            assertTrue(endpoint.path().startsWith("/admin/life-state/"));
            assertEquals(AiChatbotPlugin.MANAGE_PERMISSION, endpoint.permission());
        }
    }

    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(condition.getAsBoolean(), "后台任务未按时完成");
    }
    static final class MutableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-11-02T00:30:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration duration) { now = now.plus(duration); }
    }
    private static final class Fixture implements AutoCloseable {
        final ChatbotTestSupport.Documents documents = new ChatbotTestSupport.Documents();
        final AiChatbotPolicyService policies = new AiChatbotPolicyService(documents);
        final MutableClock clock = new MutableClock();
        final AiChatbotModelFallback models = new AiChatbotModelFallback(clock, Duration.ofSeconds(2));
        final AtomicInteger calls = new AtomicInteger();
        final List<PluginAiChatRequest> requests = new CopyOnWriteArrayList<>();
        volatile Function<PluginAiChatRequest, CompletableFuture<PluginAiChatResponse>> reply = request ->
                CompletableFuture.completedFuture(new PluginAiChatResponse(answer(request.userPrompt().substring(5, 15)), List.of()));
        final PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            if (!method.equals("chat")) throw new AssertionError("生成生活状态只能调用普通无工具对话");
            var request = (PluginAiChatRequest) args[0]; calls.incrementAndGet(); requests.add(request); return reply.apply(request);
        });
        AiChatbotLifeStateService life = new AiChatbotLifeStateService(documents, policies, ai, models, clock);
        void enable(String connection, String channel, String timezone) { life.saveSettings(new Settings(connection, channel, true, timezone, 3, "", null)); }
        void idle() throws Exception { await(() -> !life.status("connection", "group").running()); }
        @Override public void close() { life.close(); models.close(); }
    }
}
