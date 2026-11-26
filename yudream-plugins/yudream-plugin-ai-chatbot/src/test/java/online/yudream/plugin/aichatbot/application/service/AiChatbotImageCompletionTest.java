package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AiChatbotImageCompletionTest {
    private static final PluginAiExecutionContext CONTEXT = new PluginAiExecutionContext(null, "qq", "connection",
            "group", "message", "MENTION", "trace", List.of(), List.of("image.generate"));
    private static final PluginAiToolResult IMAGE = new PluginAiToolResult("generate", "图片已生成", Map.of(
            "providerCode", "image-provider", "modelCode", "image-model", "imageIndex", 100001,
            "hits", List.of(Map.of("images", List.of(Map.of("index", 100001, "url", "/api/files/123/content"))))));

    private static PluginAiRunSnapshot snapshot(String status, List<PluginAiToolResult> tools) {
        return new PluginAiRunSnapshot("run", "session", status, "1", "", "", tools, "", false, null);
    }

    @Test void normalHostCompletionIsPreservedWithoutPollingOrCancellation() throws Exception {
        var pending = new CompletableFuture<PluginAiChatResponse>();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            fail("Normal completion must not poll or cancel a running host task"); return null;
        });
        try (var images = new AiChatbotImageCompletion(ai)) {
            var result = images.observe(new PluginAiRunHandle("run", pending), CONTEXT).toCompletableFuture();
            assertFalse(result.isDone()); assertFalse(pending.isCancelled());
            var completed = new PluginAiChatResponse("{\"messages\":[\"图片已生成。[[wiki-image:100001]]\"]}", List.of(IMAGE), "run", "COMPLETED");
            pending.complete(completed);
            var response = result.get(2, TimeUnit.SECONDS);
            assertSame(completed, response);
            assertEquals("COMPLETED", response.status());
            assertEquals(List.of(IMAGE), response.toolResults());
            assertEquals(List.of("图片已生成。[[wiki-image:100001]]"), AiChatbotReplyPlan.parse(response.content(), 2).messages());
            assertFalse(pending.isCancelled());
        }
    }

    @Test void relay520AndTimeoutRecoverSavedImageBeforeFallbackCanSubmitAnotherRun() throws Exception {
        for (Throwable failure : List.of(new IllegalStateException("bad response status code 520"), new TimeoutException())) {
            var starts = new AtomicInteger();
            var host = new CompletableFuture<PluginAiChatResponse>();
            PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
                if (method.equals("startAgent")) { starts.incrementAndGet(); return new PluginAiRunHandle("run", host); }
                assertEquals("getRun", method); return snapshot("FAILED", List.of(IMAGE));
            });
            var policy = ChatbotTestSupport.policy(Map.of("chatModels", Map.of("providerCode", "p", "modelCode", "primary",
                    "fallbackModels", List.of(Map.of("providerCode", "p", "modelCode", "backup")))));
            try (var images = new AiChatbotImageCompletion(ai); var models = new AiChatbotModelFallback()) {
                var request = new PluginAiChatRequest("s", "画一张图片", null, null, List.of(), CONTEXT, true);
                var result = new AiChatbotAgentService(ai, models, images).run(policy, request, id -> {}).toCompletableFuture();
                host.completeExceptionally(failure);
                assertEquals(List.of(IMAGE), result.get(2, TimeUnit.SECONDS).toolResults());
                assertEquals(1, starts.get());
            }
        }
    }

    @Test void ordinaryChatPassesThroughWithoutInventingImages() throws Exception {
        var host = new CompletableFuture<PluginAiChatResponse>();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> snapshot("COMPLETED", List.of()));
        try (var images = new AiChatbotImageCompletion(ai)) {
            var result = images.observe(new PluginAiRunHandle("run", host), CONTEXT).toCompletableFuture();
            var answer = new PluginAiChatResponse("正常回复", List.of(), "run", "COMPLETED");
            host.complete(answer);
            assertSame(answer, result.get(2, TimeUnit.SECONDS));
        }
    }

    @Test void incompleteBlockedForeignAndCancelledResultsNeverBecomeSuccessfulImages() {
        var invalid = List.of(snapshot("FAILED", List.of()),
                snapshot("FAILED", List.of(new PluginAiToolResult("blocked", "禁止生成此类图片", IMAGE.payload()))),
                snapshot("FAILED", List.of(new PluginAiToolResult("generate", "只有描述", Map.of("imageIndex", 100001)))),
                snapshot("CANCELLED", List.of(IMAGE)), snapshot("WAITING", List.of(IMAGE)),
                new PluginAiRunSnapshot("another-run", "s", "FAILED", "1", "", "", List.of(IMAGE), "", false, null));
        for (var snapshot : invalid) {
            PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> snapshot);
            try (var images = new AiChatbotImageCompletion(ai)) {
                var failure = new TimeoutException("original timeout");
                var result = images.observe(new PluginAiRunHandle("run", CompletableFuture.failedFuture(failure)), CONTEXT).toCompletableFuture();
                assertSame(failure, assertThrows(CompletionException.class, result::join).getCause());
            }
        }
    }

    @Test void userCancellationAndPermissionFailureNeverRecoverOrSendSavedImages() {
        var reads = new AtomicInteger();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            reads.incrementAndGet(); return snapshot("RUNNING", List.of(IMAGE));
        });
        try (var images = new AiChatbotImageCompletion(ai)) {
            var host = new CompletableFuture<PluginAiChatResponse>();
            var result = images.observe(new PluginAiRunHandle("run", host), CONTEXT).toCompletableFuture();
            result.cancel(true); assertTrue(host.isCancelled());
            var failure = new SecurityException("denied");
            var denied = images.observe(new PluginAiRunHandle("run", CompletableFuture.failedFuture(failure)), CONTEXT).toCompletableFuture();
            assertSame(failure, assertThrows(CompletionException.class, denied::join).getCause());
            assertEquals(0, reads.get());
        }
    }

    @Test void pluginUnloadCancelsOutstandingHostRuns() {
        var host = new CompletableFuture<PluginAiChatResponse>();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> null);
        var images = new AiChatbotImageCompletion(ai);
        var result = images.observe(new PluginAiRunHandle("run", host), CONTEXT).toCompletableFuture();
        images.close(); assertTrue(result.isCancelled()); assertTrue(host.isCancelled());
    }

    @Test void pendingApprovalPreservesTheInteractionAndDoesNotDeliverImages() {
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            fail("Approval must not query or deliver image results"); return null;
        });
        try (var images = new AiChatbotImageCompletion(ai)) {
            var host = CompletableFuture.completedFuture(new PluginAiChatResponse("", List.of(IMAGE), "run", "WAITING"));
            var result = images.observe(new PluginAiRunHandle("run", host), CONTEXT).toCompletableFuture();
            assertInstanceOf(PluginAiInteractionRequiredException.class, assertThrows(CompletionException.class, result::join).getCause());
        }
    }
}
