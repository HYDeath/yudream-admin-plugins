package online.yudream.plugin.aichatbot.application.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** 入站观察不等待模型；同一群最多运行一轮，其间的发言合并到下一轮。 */
final class AiChatbotTurnScheduler<T> implements AutoCloseable {
    record Batch<T>(List<T> messages, long revision, CompletableFuture<Void> expiration) { }
    private final ScheduledThreadPoolExecutor clock = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("ai-chatbot-turn-clock").factory());
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), Thread.ofPlatform().daemon().name("ai-chatbot-turn-", 0).factory());
    private final Map<String, Slot> slots = new HashMap<>();
    private final Set<CompletableFuture<Void>> completions = new HashSet<>();
    private final AtomicLong revisions = new AtomicLong();
    private boolean closed;
    private int pending;
    private final long timeoutMillis;

    AiChatbotTurnScheduler() { this(120_000); }
    AiChatbotTurnScheduler(long timeoutMillis) {
        this.timeoutMillis = timeoutMillis;
        clock.setRemoveOnCancelPolicy(true);
    }

    synchronized long arrived(String group) {
        if (closed) return -1;
        Slot slot = slots.get(group);
        if (slot == null) {
            long cutoff = System.currentTimeMillis() - 1_800_000;
            slots.entrySet().removeIf(entry -> !entry.getValue().running && entry.getValue().messages.isEmpty()
                    && entry.getValue().lastArrival < cutoff);
            if (slots.size() >= 2000) throw new IllegalStateException("群聊观察会话已达上限");
            slot = new Slot(); slots.put(group, slot);
        }
        slot.lastArrival = System.currentTimeMillis();
        return slot.latest = revisions.incrementAndGet();
    }

    synchronized boolean current(String group, long revision) {
        Slot slot = slots.get(group);
        return !closed && slot != null && slot.latest == revision;
    }

    synchronized boolean running(String group, long revision) {
        Slot slot = slots.get(group);
        return !closed && slot != null && slot.running && slot.activeRevision == revision;
    }

    synchronized long latest(String group) {
        Slot slot = slots.get(group);
        return slot == null ? -1 : slot.latest;
    }

    synchronized CompletionStage<Void> submit(String group, T message, long revision, int waitMillis, int maxWaitMillis,
            Function<Batch<T>, CompletionStage<Void>> action) {
        return submit(group, message, revision, waitMillis, maxWaitMillis, 0, action);
    }

    synchronized CompletionStage<Void> submit(String group, T message, long revision, int waitMillis, int maxWaitMillis,
            long notBefore, Function<Batch<T>, CompletionStage<Void>> action) {
        if (closed) return CompletableFuture.completedFuture(null);
        Slot slot = slots.get(group);
        if (slot == null) throw new IllegalStateException("群消息尚未进入观察流");
        if (pending >= 512 || slot.messages.size() >= 64)
            return CompletableFuture.failedFuture(new IllegalStateException("群聊待处理轮次已满；消息已保留在上下文"));
        var completion = new CompletableFuture<Void>();
        completions.add(completion);
        if (slot.messages.isEmpty()) {
            slot.firstPendingAt = System.currentTimeMillis(); slot.notBefore = notBefore;
        } else slot.notBefore = Math.min(slot.notBefore, notBefore);
        slot.messages.add(message); slot.revision = Math.max(slot.revision, revision);
        slot.waiters.add(completion); slot.lastPendingAt = System.currentTimeMillis();
        slot.waitMillis = waitMillis; slot.maxWaitMillis = maxWaitMillis; slot.action = action;
        pending++;
        schedule(group, slot);
        return completion;
    }

    private void schedule(String group, Slot slot) {
        if (slot.running || closed || slot.messages.isEmpty()) return;
        if (slot.timer != null) slot.timer.cancel(false);
        long now = System.currentTimeMillis();
        long due = Math.max(slot.notBefore,
                Math.min(slot.lastPendingAt + slot.waitMillis, slot.firstPendingAt + slot.maxWaitMillis));
        long generation = ++slot.timerGeneration;
        slot.timer = clock.schedule(() -> start(group, slot, generation), Math.max(0, due - now), TimeUnit.MILLISECONDS);
    }

    private synchronized void start(String group, Slot slot, long generation) {
        // 已到期但尚未取得锁的旧回调不能抢跑新消息重置后的静默窗口。
        if (closed || slot.running || slot.messages.isEmpty() || generation != slot.timerGeneration) return;
        slot.running = true; slot.timer = null; slot.activeRevision = slot.revision;
        var batch = new Batch<>(List.copyOf(slot.messages), slot.revision, new CompletableFuture<Void>());
        var waiters = List.copyOf(slot.waiters);
        var action = slot.action;
        pending -= slot.messages.size(); slot.messages.clear(); slot.waiters.clear();
        CompletableFuture<Void> run;
        try { run = CompletableFuture.supplyAsync(() -> {
            synchronized (this) { if (closed) return CompletableFuture.<Void>completedFuture(null); }
            return action.apply(batch);
        }, workers).thenCompose(stage -> stage).toCompletableFuture().orTimeout(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (RuntimeException error) { run = CompletableFuture.failedFuture(error); }
        run.whenComplete((ignored, error) -> {
            synchronized (this) {
                // 超时后使旧轮次失效，迟到的模型与分条消息不能再发往群里。
                if (error != null && slot.latest == batch.revision()) slot.latest = revisions.incrementAndGet();
                slot.running = false; slot.activeRevision = 0;
                schedule(group, slot);
            }
            // 轮次生命周期单独通知调用者：原 action 可能仍在等待远端模型，不能等迟到结果才标记超时。
            if (error == null) batch.expiration().complete(null);
            else batch.expiration().completeExceptionally(error);
            for (var waiter : waiters) {
                if (error == null) waiter.complete(null); else waiter.completeExceptionally(error);
                synchronized (this) { completions.remove(waiter); }
            }
        });
    }

    @Override public synchronized void close() {
        closed = true; clock.shutdownNow(); workers.shutdownNow();
        for (var completion : List.copyOf(completions)) completion.cancel(false);
        completions.clear(); slots.clear(); pending = 0;
    }

    private final class Slot {
        final List<T> messages = new ArrayList<>();
        final List<CompletableFuture<Void>> waiters = new ArrayList<>();
        long latest, revision, activeRevision, firstPendingAt, lastPendingAt, lastArrival, notBefore, timerGeneration;
        boolean running;
        int waitMillis, maxWaitMillis;
        ScheduledFuture<?> timer;
        Function<Batch<T>, CompletionStage<Void>> action;
    }
}
