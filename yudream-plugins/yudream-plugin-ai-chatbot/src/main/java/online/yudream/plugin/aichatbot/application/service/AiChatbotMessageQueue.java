package online.yudream.plugin.aichatbot.application.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** 同一群按到达顺序处理；有界积压和去重保护事件回调线程及外部模型配额。 */
public final class AiChatbotMessageQueue implements AutoCloseable {
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), runnable -> { Thread thread = new Thread(runnable, "ai-chatbot-message"); thread.setDaemon(true); return thread; });
    private final Map<String, CompletableFuture<Void>> tails = new LinkedHashMap<>();
    private final Map<String, Integer> pending = new LinkedHashMap<>();
    private final Map<String, Long> seen = new LinkedHashMap<>();
    private final Set<CompletableFuture<Void>> jobs = new HashSet<>();
    private boolean closed;
    private int total;

    public synchronized CompletionStage<Void> submit(String group, String eventId, Supplier<CompletionStage<Void>> action) {
        if (closed) return CompletableFuture.completedFuture(null);
        long now = System.currentTimeMillis();
        seen.entrySet().removeIf(entry -> now - entry.getValue() > 600_000);
        String id = eventId == null || eventId.isBlank() ? "" : group + ":" + eventId;
        if (!id.isBlank() && seen.containsKey(id)) return CompletableFuture.completedFuture(null);
        if (total >= 128 || pending.getOrDefault(group, 0) >= 16)
            return CompletableFuture.failedFuture(new IllegalStateException("群聊消息积压已满，本条已跳过"));
        if (!id.isBlank()) {
            if (seen.size() >= 10_000) seen.remove(seen.keySet().iterator().next());
            seen.put(id, now);
        }
        total++; pending.merge(group, 1, Integer::sum);
        CompletableFuture<Void> previous = tails.getOrDefault(group, CompletableFuture.completedFuture(null));
        CompletableFuture<Void> next = previous.handle((value, error) -> null).thenComposeAsync(ignored -> {
            synchronized (this) { if (closed) return CompletableFuture.completedFuture(null); }
            return action.get();
        }, executor).toCompletableFuture();
        tails.put(group, next);
        jobs.add(next);
        next.whenComplete((value, error) -> completed(group, next));
        return next;
    }

    private synchronized void completed(String group, CompletableFuture<Void> future) {
        jobs.remove(future);
        tails.remove(group, future);
        if (pending.containsKey(group)) {
            int remaining = pending.get(group) - 1;
            if (remaining <= 0) pending.remove(group); else pending.put(group, remaining);
            total--;
        }
    }
    @Override public synchronized void close() {
        closed = true;
        executor.shutdownNow();
        for (var job : Set.copyOf(jobs)) job.cancel(true);
        tails.clear(); pending.clear(); seen.clear(); jobs.clear(); total = 0;
    }
}
