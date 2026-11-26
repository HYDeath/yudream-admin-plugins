package online.yudream.plugin.aichatbot.application.service;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotTurnSchedulerTest {
    @Test void tenMessagesStillWaitForSilenceBeforeOneCombinedDecision() throws Exception {
        try (var turns = new AiChatbotTurnScheduler<String>()) {
            var started = new CompletableFuture<List<String>>();
            var waiters = new java.util.ArrayList<CompletableFuture<Void>>();
            for (int i = 0; i < 10; i++) waiters.add(turns.submit("g", "m" + i, turns.arrived("g"), 300, 1000,
                    batch -> { started.complete(batch.messages()); return CompletableFuture.completedFuture(null); }).toCompletableFuture());
            assertThrows(java.util.concurrent.TimeoutException.class, () -> started.get(100, TimeUnit.MILLISECONDS));
            assertEquals(10, started.get(2, TimeUnit.SECONDS).size());
            CompletableFuture.allOf(waiters.toArray(CompletableFuture[]::new)).get(2, TimeUnit.SECONDS);
        }
    }

    @Test void newMessageRestartsSilenceAndBothMessagesReachTheDecision() throws Exception {
        try (var turns = new AiChatbotTurnScheduler<String>()) {
            var started = new CompletableFuture<List<String>>();
            java.util.function.Function<AiChatbotTurnScheduler.Batch<String>, java.util.concurrent.CompletionStage<Void>> action = batch -> {
                started.complete(batch.messages()); return CompletableFuture.completedFuture(null);
            };
            var first = turns.submit("g", "first", turns.arrived("g"), 400, 1500, action);
            Thread.sleep(200);
            var second = turns.submit("g", "second", turns.arrived("g"), 400, 1500, action);
            assertThrows(java.util.concurrent.TimeoutException.class, () -> started.get(250, TimeUnit.MILLISECONDS));
            assertEquals(List.of("first", "second"), started.get(2, TimeUnit.SECONDS));
            CompletableFuture.allOf(first.toCompletableFuture(), second.toCompletableFuture()).get(2, TimeUnit.SECONDS);
        }
    }

    @Test void maximumWaitPreventsRepeatedMessagesFromPostponingForever() throws Exception {
        try (var turns = new AiChatbotTurnScheduler<String>()) {
            var started = new CompletableFuture<List<String>>();
            java.util.function.Function<AiChatbotTurnScheduler.Batch<String>, java.util.concurrent.CompletionStage<Void>> action = batch -> {
                started.complete(batch.messages()); return CompletableFuture.completedFuture(null);
            };
            turns.submit("g", "first", turns.arrived("g"), 1000, 400, action);
            Thread.sleep(150);
            turns.submit("g", "second", turns.arrived("g"), 1000, 400, action);
            assertEquals(List.of("first", "second"), started.get(600, TimeUnit.MILLISECONDS));
        }
    }

    @Test void deferredBurstRemainsPendingAndDoesNotBypassEvaluationInterval() throws Exception {
        try (var turns = new AiChatbotTurnScheduler<String>()) {
            var started = new CompletableFuture<List<String>>();
            var waiters = new java.util.ArrayList<CompletableFuture<Void>>();
            long notBefore = System.currentTimeMillis() + 350;
            for (int i = 0; i < 10; i++) waiters.add(turns.submit("g", "m" + i, turns.arrived("g"), 0, 100, notBefore,
                    batch -> { started.complete(batch.messages()); return CompletableFuture.completedFuture(null); }).toCompletableFuture());
            assertThrows(java.util.concurrent.TimeoutException.class, () -> started.get(50, TimeUnit.MILLISECONDS));
            assertEquals(10, started.get(2, TimeUnit.SECONDS).size());
            CompletableFuture.allOf(waiters.toArray(CompletableFuture[]::new)).get(2, TimeUnit.SECONDS);
        }
    }
    @Test void explicitMentionCanBringForwardAnAlreadyDeferredNaturalTurn() throws Exception {
        try (var turns = new AiChatbotTurnScheduler<String>()) {
            var seen = new CopyOnWriteArrayList<List<String>>();
            java.util.function.Function<AiChatbotTurnScheduler.Batch<String>, java.util.concurrent.CompletionStage<Void>> action = batch -> {
                seen.add(batch.messages()); return CompletableFuture.completedFuture(null);
            };
            var natural = turns.submit("g", "自然发言", turns.arrived("g"), 0, 100, System.currentTimeMillis() + 5000, action);
            var mention = turns.submit("g", "明确 @", turns.arrived("g"), 0, 100, 0, action);
            CompletableFuture.allOf(natural.toCompletableFuture(), mention.toCompletableFuture()).get(2, TimeUnit.SECONDS);
            assertEquals(List.of(List.of("自然发言", "明确 @")), seen);
        }
    }
    @Test void mergesBurstAndKeepsObservingDuringAnActiveTurn() throws Exception {
        try (var turns = new AiChatbotTurnScheduler<String>()) {
            var started = new CompletableFuture<Void>();
            var gate = new CompletableFuture<Void>();
            var batches = new CopyOnWriteArrayList<List<String>>();
            java.util.function.Function<AiChatbotTurnScheduler.Batch<String>, java.util.concurrent.CompletionStage<Void>> action = batch -> {
                batches.add(batch.messages()); started.complete(null);
                return batches.size() == 1 ? gate : CompletableFuture.completedFuture(null);
            };
            long firstRevision = turns.arrived("g");
            var a = turns.submit("g", "a", firstRevision, 50, 300, action);
            long secondRevision = turns.arrived("g");
            var b = turns.submit("g", "b", secondRevision, 50, 300, action);
            started.get(2, TimeUnit.SECONDS);
            assertEquals(List.of(List.of("a", "b")), batches);
            assertTrue(turns.running("g", secondRevision));
            long nextRevision = turns.arrived("g");
            var c = turns.submit("g", "c", nextRevision, 0, 300, action);
            assertFalse(turns.current("g", secondRevision));
            assertFalse(c.toCompletableFuture().isDone());
            // 同群 AI 忙时另一群仍可运行。
            var other = turns.submit("other", "d", turns.arrived("other"), 0, 300, batch -> CompletableFuture.completedFuture(null));
            other.toCompletableFuture().get(2, TimeUnit.SECONDS);
            gate.complete(null);
            CompletableFuture.allOf(a.toCompletableFuture(), b.toCompletableFuture(), c.toCompletableFuture()).get(2, TimeUnit.SECONDS);
            assertEquals(List.of(List.of("a", "b"), List.of("c")), batches);
        }
    }

    @Test void expiredTurnCannotSendAndPendingTurnRecovers() throws Exception {
        try (var turns = new AiChatbotTurnScheduler<String>(60)) {
            var started = new CompletableFuture<Void>();
            long old = turns.arrived("g");
            var first = turns.submit("g", "a", old, 0, 20, batch -> { started.complete(null); return new CompletableFuture<>(); });
            started.get(1, TimeUnit.SECONDS);
            var next = turns.submit("g", "b", turns.arrived("g"), 0, 20, batch -> CompletableFuture.completedFuture(null));
            assertThrows(java.util.concurrent.ExecutionException.class, () -> first.toCompletableFuture().get(1, TimeUnit.SECONDS));
            next.toCompletableFuture().get(1, TimeUnit.SECONDS);
            assertFalse(turns.running("g", old));
            assertFalse(turns.current("g", old));
        }
    }

    @Test void closeReleasesBothActiveAndWaitingCallers() throws Exception {
        var turns = new AiChatbotTurnScheduler<String>();
        var started = new CompletableFuture<Void>();
        var first = turns.submit("g", "a", turns.arrived("g"), 0, 20, batch -> { started.complete(null); return new CompletableFuture<>(); });
        started.get(1, TimeUnit.SECONDS);
        var next = turns.submit("g", "b", turns.arrived("g"), 0, 20, batch -> CompletableFuture.completedFuture(null));
        turns.close();
        assertTrue(first.toCompletableFuture().isDone()); assertTrue(next.toCompletableFuture().isDone());
    }
}
