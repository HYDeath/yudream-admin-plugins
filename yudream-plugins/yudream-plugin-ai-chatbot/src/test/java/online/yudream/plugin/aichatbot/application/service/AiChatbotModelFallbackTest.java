package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotModelPolicy;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotModelPolicy.Model;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AiChatbotModelFallbackTest {
    @Test void publicToolFailuresDoNotDisableTheChatModelOrRetryAcrossModels() {
        try (var router = new AiChatbotModelFallback()) {
            var calls = new AtomicInteger();
            assertThrows(CompletionException.class, () -> router.run("chat:c:g", POLICY, REQUEST, request -> {
                calls.incrementAndGet(); return CompletableFuture.failedFuture(new IllegalStateException("网页搜索暂不可用"));
            }).toCompletableFuture().join());
            assertEquals(1, calls.get());
            assertEquals("恢复", router.run("chat:c:g", POLICY, REQUEST, request -> reply("恢复")).toCompletableFuture().join().content());
        }
    }
    private static final AiChatbotModelPolicy POLICY = new AiChatbotModelPolicy("first", "model-a",
            List.of(new Model("second", "model-b"), new Model("third", "model-c")));
    private static final PluginAiChatRequest REQUEST = new PluginAiChatRequest("system", "question", null, null,
            List.of(new PluginAiChatMessage("user", "history")),
            new PluginAiExecutionContext(9007199254740999L, "qq", "connection", "group", "message", "MENTION", "trace", List.of("read"), List.of("safe")),
            true, "session", List.of("data:image/png;base64,AQ=="));

    @Test void fallsBackInOrderForSynchronousAndAsynchronousFailuresAndPreservesTheRequest() {
        var calls = new ArrayList<PluginAiChatRequest>();
        try (var router = new AiChatbotModelFallback()) {
            var response = router.run("chat", POLICY, REQUEST, selected -> {
                calls.add(selected);
                if (selected.providerCode().equals("first")) throw new IllegalStateException("端点失效");
                if (selected.providerCode().equals("second")) return CompletableFuture.failedFuture(new IllegalStateException("限流"));
                return reply("answer");
            }).toCompletableFuture().join();
            assertEquals("answer", response.content());
            assertEquals(List.of("model-a", "model-b", "model-c"), calls.stream().map(PluginAiChatRequest::modelCode).toList());
            for (var selected : calls) {
                assertEquals(REQUEST.systemPrompt(), selected.systemPrompt());
                assertEquals(REQUEST.userPrompt(), selected.userPrompt());
                assertEquals(REQUEST.history(), selected.history());
                assertSame(REQUEST.executionContext(), selected.executionContext());
                assertTrue(selected.toolCallingEnabled());
                assertEquals(REQUEST.sessionId(), selected.sessionId());
                assertEquals(REQUEST.imageDataUrls(), selected.imageDataUrls());
            }
        }
    }

    @Test void skipsFailedModelsForExactlyFiveMinutesThenReturnsToTheHighestPriorityModel() {
        var clock = new MutableClock();
        var calls = new ArrayList<String>();
        try (var router = new AiChatbotModelFallback(clock, Duration.ofSeconds(90))) {
            java.util.function.Function<PluginAiChatRequest, CompletionStage<PluginAiChatResponse>> invoke = request -> {
                calls.add(request.modelCode());
                return clock.millis() < 300_000 && request.modelCode().equals("model-a")
                        ? CompletableFuture.failedFuture(new IllegalStateException("down")) : reply("ok");
            };
            router.run("chat", POLICY, REQUEST, invoke).toCompletableFuture().join();
            clock.now = 299_999;
            router.run("chat", POLICY, REQUEST, invoke).toCompletableFuture().join();
            assertEquals(List.of("model-a", "model-b", "model-b"), calls);
            clock.now = 300_000;
            router.run("chat", POLICY, REQUEST, invoke).toCompletableFuture().join();
            router.run("chat", POLICY, REQUEST, invoke).toCompletableFuture().join();
            assertEquals(List.of("model-a", "model-b", "model-b", "model-a", "model-a"), calls);
        }
    }

    @Test void exhaustingTheListDoesNotLoopOrUseUnconfiguredModels() {
        var clock = new MutableClock(); var calls = new AtomicInteger();
        try (var router = new AiChatbotModelFallback(clock, Duration.ofSeconds(90))) {
            java.util.function.Function<PluginAiChatRequest, CompletionStage<PluginAiChatResponse>> down = request -> {
                calls.incrementAndGet(); return CompletableFuture.failedFuture(new IllegalStateException("down"));
            };
            assertThrows(CompletionException.class, () -> router.run("chat", POLICY, REQUEST, down).toCompletableFuture().join());
            assertEquals(3, calls.get());
            assertThrows(CompletionException.class, () -> router.run("chat", POLICY, REQUEST, down).toCompletableFuture().join());
            assertEquals(3, calls.get());
            clock.now = 300_000;
            assertThrows(CompletionException.class, () -> router.run("chat", POLICY, REQUEST, down).toCompletableFuture().join());
            assertEquals(6, calls.get());
        }
    }

    @Test void slowToolWorkflowDoesNotDisableTheNextConversationForFiveMinutes() {
        try (var router = new AiChatbotModelFallback()) {
            var single = new AiChatbotModelPolicy("first", "model-a", List.of());
            assertThrows(CompletionException.class, () -> router.run("chat", single, REQUEST,
                    request -> CompletableFuture.failedFuture(new TimeoutException())).toCompletableFuture().join());
            assertEquals("recovered", router.run("chat", single, REQUEST, request -> reply("recovered"))
                    .toCompletableFuture().join().content());
        }
    }

    @Test void memoryAndChatDoNotShareFailureState() {
        var calls = new ArrayList<String>();
        try (var router = new AiChatbotModelFallback()) {
            java.util.function.Function<PluginAiChatRequest, CompletionStage<PluginAiChatResponse>> invoke = request -> {
                calls.add(request.modelCode());
                return request.modelCode().equals("model-a") ? CompletableFuture.failedFuture(new IllegalStateException("down")) : reply("ok");
            };
            router.run("chat:c:g", POLICY, REQUEST, invoke).toCompletableFuture().join();
            router.run("memory:c:g", POLICY, REQUEST, invoke).toCompletableFuture().join();
            router.run("chat:c:other", POLICY, REQUEST, invoke).toCompletableFuture().join();
            assertEquals(List.of("model-a", "model-b", "model-a", "model-b", "model-a", "model-b"), calls);
        }
    }

    @Test void invalidAndEmptyResponsesFallBackBeforeAcceptingAResult() {
        try (var router = new AiChatbotModelFallback()) {
            var value = router.run("memory", POLICY, REQUEST, request -> reply(switch (request.modelCode()) {
                case "model-a" -> "";
                case "model-b" -> "invalid";
                default -> "42";
            }), response -> Integer.parseInt(response.content())).toCompletableFuture().join();
            assertEquals(42, value);
        }
    }

    @Test void timeoutCancelsTheFailedAttemptAndUsesTheNextModel() throws Exception {
        var stalled = new CompletableFuture<PluginAiChatResponse>();
        try (var router = new AiChatbotModelFallback(Clock.systemUTC(), Duration.ofMillis(20))) {
            var response = router.run("chat", POLICY, REQUEST,
                    request -> request.modelCode().equals("model-a") ? stalled : reply("backup")).toCompletableFuture().get(2, TimeUnit.SECONDS);
            assertEquals("backup", response.content());
            assertTrue(stalled.isCancelled());
            assertFalse(stalled.complete(new PluginAiChatResponse("late answer", List.of())));
        }
    }

    @Test void cancellationAndDisposalStopTheCurrentAttemptAndPreventFallbacks() {
        var calls = new AtomicInteger(); var stalled = new CompletableFuture<PluginAiChatResponse>();
        var router = new AiChatbotModelFallback();
        var result = router.run("chat", POLICY, REQUEST, request -> { calls.incrementAndGet(); return stalled; }).toCompletableFuture();
        result.cancel(true);
        assertTrue(stalled.isCancelled()); assertEquals(1, calls.get());
        var other = new CompletableFuture<PluginAiChatResponse>();
        var pending = router.run("memory", POLICY, REQUEST, request -> other).toCompletableFuture();
        router.close();
        assertTrue(pending.isCancelled()); assertTrue(other.isCancelled());
        assertTrue(router.run("closed", POLICY, REQUEST, request -> { fail("must not invoke after close"); return reply("bad"); }).toCompletableFuture().isCancelled());
    }

    @Test void permissionFailuresAndUpstreamCancellationDoNotTriggerAnotherModel() {
        var calls = new AtomicInteger();
        try (var router = new AiChatbotModelFallback()) {
            var result = router.run("chat", POLICY, REQUEST, request -> { calls.incrementAndGet(); return CompletableFuture.failedFuture(new SecurityException("denied")); });
            assertInstanceOf(SecurityException.class, assertThrows(CompletionException.class, () -> result.toCompletableFuture().join()).getCause());
            var cancelled = router.run("memory", POLICY, REQUEST, request -> { calls.incrementAndGet(); return CompletableFuture.failedFuture(new CancellationException()); });
            assertTrue(cancelled.toCompletableFuture().isCancelled());
            var approval = router.run("approval", POLICY, REQUEST, request -> { calls.incrementAndGet(); return CompletableFuture.failedFuture(new PluginAiInteractionRequiredException("run")); });
            assertInstanceOf(PluginAiInteractionRequiredException.class, assertThrows(CompletionException.class, () -> approval.toCompletableFuture().join()).getCause());
            assertEquals(3, calls.get());
        }
    }

    @Test void pendingApprovalIsReturnedWithoutStartingAnotherRun() {
        var calls = new AtomicInteger();
        try (var router = new AiChatbotModelFallback()) {
            var response = router.run("chat", POLICY, REQUEST, request -> {
                calls.incrementAndGet(); return CompletableFuture.completedFuture(new PluginAiChatResponse("", List.of(), "run", "AWAITING_APPROVAL"));
            }).toCompletableFuture().join();
            assertEquals("run", response.runId()); assertEquals(1, calls.get());
        }
    }

    @Test void legacyEmptyPolicyKeepsRequestModelAndNewSelectionsAreNotBlockedByOldFailures() {
        var calls = new ArrayList<String>();
        try (var router = new AiChatbotModelFallback()) {
            var request = new PluginAiChatRequest("system", "q", "legacy", "old", List.of(), null, false);
            router.run("chat", AiChatbotModelPolicy.defaults(), request, selected -> { calls.add(selected.modelCode()); return reply("ok"); }).toCompletableFuture().join();
            assertThrows(CompletionException.class, () -> router.run("chat", AiChatbotModelPolicy.defaults(), request,
                    selected -> CompletableFuture.failedFuture(new IllegalStateException("old down"))).toCompletableFuture().join());
            router.run("chat", new AiChatbotModelPolicy("new", "new-model", List.of()), request,
                    selected -> { calls.add(selected.modelCode()); return reply("ok"); }).toCompletableFuture().join();
            assertEquals(List.of("old", "new-model"), calls);
        }
    }

    private static CompletableFuture<PluginAiChatResponse> reply(String content) { return CompletableFuture.completedFuture(new PluginAiChatResponse(content, List.of())); }
    private static final class MutableClock extends Clock {
        private long now;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now); }
        @Override public long millis() { return now; }
    }
}
