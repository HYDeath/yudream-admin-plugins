package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

/** 宿主异常结束时恢复本轮已落库图片；正常运行由宿主原生工具终止点完成。 */
public final class AiChatbotImageCompletion implements AutoCloseable {
    private final PluginAiService ai;
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();

    public AiChatbotImageCompletion(PluginAiService ai) { this.ai = ai; }

    CompletionStage<PluginAiChatResponse> observe(PluginAiRunHandle handle, PluginAiExecutionContext context) {
        var result = new CompletableFuture<PluginAiChatResponse>();
        pending.add(result);
        result.whenComplete((value, error) -> {
            pending.remove(result);
            // 只把用户取消向上传递；正常图片结果不能将宿主任务标为取消。
            if (result.isCancelled()) handle.result().toCompletableFuture().cancel(true);
        });
        handle.result().whenComplete((value, error) -> {
            if (result.isDone()) return;
            Throwable cause = error;
            while ((cause instanceof CompletionException || cause instanceof ExecutionException)
                    && cause.getCause() != null) cause = cause.getCause();
            if (value != null && "WAITING".equals(value.status())) {
                result.completeExceptionally(new PluginAiInteractionRequiredException(handle.runId()));
                return;
            }
            if (cause instanceof CancellationException || cause instanceof SecurityException
                    || cause instanceof PluginAiInteractionRequiredException
                    || value != null && "CANCELLED".equals(value.status())) {
                if (error != null) result.completeExceptionally(error);
                else result.complete(value);
                return;
            }
            if (error != null || value != null && "FAILED".equals(value.status()))
                recover(handle, context, result);
            if (error != null) result.completeExceptionally(error);
            else result.complete(value);
        });
        return result;
    }

    private void recover(PluginAiRunHandle handle, PluginAiExecutionContext context,
            CompletableFuture<PluginAiChatResponse> result) {
        if (result.isDone()) return;
        try {
            var snapshot = ai.getRun(handle.runId(), context);
            if (snapshot == null || !handle.runId().equals(snapshot.runId())
                    || Set.of("CANCELLED", "WAITING").contains(snapshot.status())) return;
            for (var tool : snapshot.toolResults()) {
                Integer index = savedImageIndex(tool);
                if (index != null) {
                    result.complete(new PluginAiChatResponse(
                            "{\"messages\":[\"图片已生成。[[wiki-image:" + index + "]]\"]}",
                            List.of(tool), handle.runId(), "COMPLETED"));
                    return;
                }
            }
        } catch (RuntimeException unavailable) {
            // 旧宿主不支持查询或查询暂时失败时，仍以原始任务结果为准。
        }
    }

    private static Integer savedImageIndex(PluginAiToolResult tool) {
        if (!"generate".equals(tool.action()) || !(tool.payload().get("imageIndex") instanceof Number number)
                || !(tool.payload().get("providerCode") instanceof String provider) || provider.isBlank()
                || !(tool.payload().get("modelCode") instanceof String model) || model.isBlank()
                || number.longValue() <= 0 || number.longValue() > Integer.MAX_VALUE
                || !(tool.payload().get("hits") instanceof List<?> hits)) return null;
        int index = number.intValue();
        for (var hit : hits) {
            if (!(hit instanceof Map<?, ?> values) || !(values.get("images") instanceof List<?> images)) continue;
            for (var image : images) {
                if (image instanceof Map<?, ?> fields && fields.get("index") instanceof Number imageIndex
                        && imageIndex.longValue() == index && fields.get("url") instanceof String url
                        && url.matches("/api/files/[0-9]+/content")) return index;
            }
        }
        return null;
    }

    @Override public void close() {
        pending.forEach(result -> result.cancel(true));
    }
}
