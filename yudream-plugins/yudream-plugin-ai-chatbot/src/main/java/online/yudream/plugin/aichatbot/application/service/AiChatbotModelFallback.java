package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse;
import online.yudream.base.plugin.spi.system.ai.PluginAiInteractionRequiredException;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotModelPolicy;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotModelPolicy.Model;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.Function;

/** 按任务隔离故障状态；失败模型冷却五分钟，下一次请求按原顺序重新尝试。 */
public final class AiChatbotModelFallback implements AutoCloseable {
    private static final long COOLDOWN_MILLIS = Duration.ofMinutes(5).toMillis();
    private final Clock clock;
    private final long timeoutMillis;
    private final ConcurrentMap<FailureKey, Long> unavailableUntil = new ConcurrentHashMap<>();
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    public AiChatbotModelFallback() { this(Clock.systemUTC(), Duration.ofSeconds(180)); }
    AiChatbotModelFallback(Clock clock, Duration timeout) {
        this.clock = clock;
        this.timeoutMillis = Math.max(1, timeout.toMillis());
    }

    public CompletionStage<PluginAiChatResponse> run(String scope, AiChatbotModelPolicy policy,
            PluginAiChatRequest request, Function<PluginAiChatRequest, CompletionStage<PluginAiChatResponse>> invoke) {
        return run(scope, policy, request, invoke, Function.identity());
    }

    public <T> CompletionStage<T> run(String scope, AiChatbotModelPolicy policy, PluginAiChatRequest request,
            Function<PluginAiChatRequest, CompletionStage<PluginAiChatResponse>> invoke,
            Function<PluginAiChatResponse, T> decode) {
        policy.validate();
        var models = new ArrayList<Model>();
        models.add(new Model(policy.providerCode().isBlank() ? request.providerCode() : policy.providerCode(),
                policy.providerCode().isBlank() ? request.modelCode() : policy.modelCode()));
        for (Model model : policy.fallbackModels()) if (!models.contains(model)) models.add(model);
        unavailableUntil.entrySet().removeIf(entry -> entry.getValue() <= clock.millis());
        var result = new CompletableFuture<T>();
        pending.add(result);
        result.whenComplete((value, error) -> pending.remove(result));
        attempt(scope, List.copyOf(models), 0, request, invoke, decode, result, null);
        return result;
    }

    private <T> void attempt(String scope, List<Model> models, int start, PluginAiChatRequest request,
            Function<PluginAiChatRequest, CompletionStage<PluginAiChatResponse>> invoke,
            Function<PluginAiChatResponse, T> decode, CompletableFuture<T> result, Throwable lastError) {
        if (result.isDone()) return;
        if (closed) { result.cancel(true); return; }
        int next = start;
        while (next < models.size() && unavailableUntil.getOrDefault(new FailureKey(scope, models.get(next)), 0L) > clock.millis()) next++;
        if (next >= models.size()) {
            result.completeExceptionally(new IllegalStateException(scope.startsWith("chat:") ? "聊天模型连接正在短暂冷却，请30秒后重试；本次尚未执行查询" : "模型列表暂不可用，失败模型将在 5 分钟后重新尝试", lastError));
            return;
        }
        int index = next;
        Model model = models.get(index);
        FailureKey key = new FailureKey(scope, model);
        PluginAiChatRequest selected = new PluginAiChatRequest(request.systemPrompt(), request.userPrompt(),
                blank(model.providerCode()), blank(model.modelCode()), request.history(), request.executionContext(),
                request.toolCallingEnabled(), request.sessionId(), request.imageDataUrls());
        CompletableFuture<PluginAiChatResponse> source;
        try { source = invoke.apply(selected).toCompletableFuture(); }
        catch (RuntimeException error) { source = CompletableFuture.failedFuture(error); }
        var upstream = source;
        var timed = new CompletableFuture<PluginAiChatResponse>();
        source.whenComplete((value, error) -> { if (error == null) timed.complete(value); else timed.completeExceptionally(error); });
        result.whenComplete((value, error) -> { if (!timed.isDone()) timed.cancel(true); if (!upstream.isDone()) upstream.cancel(true); });
        timed.orTimeout(request.executionContext() != null && request.executionContext().allowedToolNames().contains("image.generate") ? Math.max(timeoutMillis, 290_000) : timeoutMillis, TimeUnit.MILLISECONDS).whenComplete((response, error) -> {
            if (result.isDone()) return;
            Throwable failure = unwrap(error);
            if (failure == null) {
                try {
                    if (response != null && "CANCELLED".equalsIgnoreCase(response.status())) throw new CancellationException("AI 请求已取消");
                    if (response != null && response.status() != null && !response.status().isBlank()
                            && !Set.of("COMPLETED", "SUCCEEDED", "SUCCESS", "FAILED").contains(response.status().toUpperCase(java.util.Locale.ROOT))) {
                        // 宿主尚未结束或等待批准的运行必须继续交给原有流程。
                        result.complete(decode.apply(response));
                        return;
                    }
                    if (response == null || response.content() == null || response.content().isBlank())
                        throw new IllegalStateException("AI 未返回可用内容");
                    if ("FAILED".equalsIgnoreCase(response.status())) throw new IllegalStateException("AI 模型执行失败");
                    T value = decode.apply(response);
                    unavailableUntil.remove(key);
                    result.complete(value);
                    return;
                } catch (RuntimeException invalid) { failure = invalid; }
            }
            if (!upstream.isDone()) upstream.cancel(true);
            if (closed || failure instanceof CancellationException || failure instanceof InterruptedException
                    || failure instanceof SecurityException || failure instanceof PluginAiInteractionRequiredException) {
                result.completeExceptionally(failure);
                return;
            }
            String message = failure == null || failure.getMessage() == null ? "" : failure.getMessage();
            if (message.matches("(?is).*(?:工具|网页|搜索|Wiki).*") ) {
                result.completeExceptionally(failure); return;
            }
            if (!(failure instanceof TimeoutException) && !message.contains("未返回可用内容") && !message.contains("模型执行失败")) unavailableUntil.put(key,
                    clock.millis() + (scope.startsWith("chat:") ? 30_000 : COOLDOWN_MILLIS));
            attempt(scope, models, index + 1, request, invoke, decode, result, failure);
        });
    }

    private static Throwable unwrap(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause() != null) error = error.getCause();
        return error;
    }
    private static String blank(String value) { return value == null || value.isBlank() ? null : value; }
    private record FailureKey(String scope, Model model) { }

    /** 管理员明确重试时仅清除当前任务范围的冷却，不影响其他群或聊天任务。 */
    void retryNow(String scope) { unavailableUntil.keySet().removeIf(key -> key.scope().equals(scope)); }

    @Override public void close() {
        closed = true;
        pending.forEach(future -> future.cancel(true));
        pending.clear();
        unavailableUntil.clear();
    }
}
