package online.yudream.plugin.aichatbot.application.service;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotMessageQueueTest {
    @Test void serializesPerGroupDeduplicatesAndRecoversAfterFailure() {
        try (var queue = new AiChatbotMessageQueue()) {
            List<Integer> calls = Collections.synchronizedList(new ArrayList<>());
            var gate = new CompletableFuture<Void>();
            var first = queue.submit("g", "1", () -> { calls.add(1); return gate; });
            queue.submit("g", "1", () -> { fail("duplicate"); return CompletableFuture.completedFuture(null); });
            var second = queue.submit("g", "2", () -> { calls.add(2); return CompletableFuture.completedFuture(null); });
            gate.completeExceptionally(new IllegalStateException("failed"));
            assertThrows(java.util.concurrent.CompletionException.class, () -> first.toCompletableFuture().join());
            second.toCompletableFuture().join();
            assertEquals(List.of(1, 2), calls);
        }
    }
    @Test void boundsBacklogAndAllowsAnotherGroupToProceed() {
        try (var queue = new AiChatbotMessageQueue()) {
            var gate = new CompletableFuture<Void>();
            for (int i = 0; i < 16; i++) queue.submit("g", String.valueOf(i), () -> gate);
            assertThrows(java.util.concurrent.CompletionException.class, () -> queue.submit("g", "overflow", () -> gate).toCompletableFuture().join());
            queue.submit("other", "one", () -> CompletableFuture.completedFuture(null)).toCompletableFuture().join();
            gate.complete(null);
        }
    }
    @Test void shutdownCompletesRunningAndWaitingQueueFutures() {
        var queue = new AiChatbotMessageQueue();
        var gate = new CompletableFuture<Void>();
        var first = queue.submit("g", "1", () -> gate).toCompletableFuture();
        var next = queue.submit("g", "2", () -> gate).toCompletableFuture();
        queue.close();
        assertTrue(first.isDone()); assertTrue(next.isDone());
    }
}
