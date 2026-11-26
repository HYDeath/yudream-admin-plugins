package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageContent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 官方 QQ 的一次富媒体消息只上传一张图；按顺序发送，始终沿用当前事件的被动回复凭据。 */
public final class AiChatbotOutboundService implements AutoCloseable {
    private final PluginMessagingService messaging;
    private final ScheduledThreadPoolExecutor clock = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("ai-chatbot-outbound").factory());
    private final Set<CompletableFuture<Void>> pauses = ConcurrentHashMap.newKeySet();
    private volatile boolean active = true;
    public record Delivered(AiChatbotWikiService.WikiRichMessage message, List<String> messageIds) { }
    static final class DeliveryException extends RuntimeException {
        DeliveryException(Throwable cause) { super("群消息发送失败", cause); }
    }
    private record Part(PluginMessageContent content, AiChatbotWikiService.WikiRichMessage original) { }
    public AiChatbotOutboundService(PluginMessagingService messaging) {
        this.messaging = messaging; clock.setRemoveOnCancelPolicy(true);
    }

    public CompletionStage<Void> send(PluginEvent event, AiChatbotWikiService.WikiRichMessage message, Map<String, Object> referrer) {
        return sendTurn(event, List.of(message), referrer, 5, 0, () -> true, ignored -> { }).thenApply(count -> null);
    }

    /** 上限按实际出站条数计算（含拆开的图片）；每条成功后立即回执，部分失败不会抹去已送达内容。 */
    public CompletionStage<Integer> sendTurn(PluginEvent event, List<AiChatbotWikiService.WikiRichMessage> messages,
            Map<String, Object> referrer, int limit, int intervalMillis, BooleanSupplier allowed, Consumer<Delivered> onSent) {
        return sendTurnChecked(event, messages, referrer, limit, intervalMillis,
                () -> CompletableFuture.completedFuture(allowed.getAsBoolean()), onSent);
    }

    public CompletionStage<Integer> sendTurnChecked(PluginEvent event, List<AiChatbotWikiService.WikiRichMessage> messages,
            Map<String, Object> referrer, int limit, int intervalMillis,
            java.util.function.Supplier<CompletionStage<Boolean>> allowed, Consumer<Delivered> onSent) {
        List<Part> parts = new ArrayList<>();
        for (var message : messages) parts.addAll(parts(event, message, referrer, parts.isEmpty()));
        CompletionStage<Integer> completion = CompletableFuture.completedFuture(0);
        var stopped = new java.util.concurrent.atomic.AtomicBoolean();
        for (var part : parts.subList(0, Math.min(limit, parts.size()))) {
            completion = completion.thenCompose(count -> {
                if (stopped.get() || !active) { stopped.set(true); return CompletableFuture.completedFuture(count); }
                CompletionStage<Void> pause = count == 0 ? CompletableFuture.completedFuture(null) : pause(intervalMillis);
                return pause.thenCompose(ignored -> active ? allowed.get() : CompletableFuture.completedFuture(false)).thenCompose(canSend -> {
                    if (!active || !canSend) { stopped.set(true); return CompletableFuture.completedFuture(count); }
                    return messaging.send(new PluginMessageRequest(event.connectionId(), event.platform(), event.selfId(), event.channelId(), part.content()))
                            .thenApply(result -> {
                                if (result == null || result.messageIds().isEmpty() || result.messageIds().stream().allMatch(id -> id == null || id.isBlank()))
                                    throw new IllegalStateException("平台未返回已发送消息的凭据");
                                if (result.degraded() && (!part.content().attachments().isEmpty() || part.content().type() == PluginMessageContent.Type.IMAGE))
                                    throw new IllegalStateException("平台未完整发送图片，本次消息未计为成功");
                                onSent.accept(new Delivered(part.original(), result.messageIds()));
                                return count + 1;
                            });
                });
            });
        }
        return completion.exceptionallyCompose(error -> CompletableFuture.failedFuture(new DeliveryException(error)));
    }

    private List<Part> parts(PluginEvent event, AiChatbotWikiService.WikiRichMessage message,
            Map<String, Object> referrer, boolean first) {
        List<Part> parts = new ArrayList<>();
        if (official(event) && !message.attachments().isEmpty()) {
            String caption = message.content();
            for (var attachment : message.attachments()) caption = caption.replace("[[" + attachment.title() + "]]", "");
            // 官方富媒体正文会被宿主省略。文字和图片分别发送，纯图片不制造空 caption / 单独 @。
            if (!AiChatbotMentionOutbound.strip(caption).isBlank())
                parts.add(new Part(new PluginMessageContent(PluginMessageContent.Type.TEXT, decorate(event, caption.strip(), first), List.of(), referrer),
                        new AiChatbotWikiService.WikiRichMessage(caption.strip(), List.of(), 0)));
            for (var attachment : message.attachments())
                parts.add(new Part(new PluginMessageContent(PluginMessageContent.Type.IMAGE, attachment.url(), List.of(), referrer),
                        new AiChatbotWikiService.WikiRichMessage("[图片]", List.of(attachment), 1)));
        } else if (!AiChatbotMentionOutbound.strip(message.content()).isBlank() || !message.attachments().isEmpty()) {
            parts.add(new Part(new PluginMessageContent(PluginMessageContent.Type.TEXT, decorate(event, message.content(), first), message.attachments(), referrer), message));
        }
        return parts;
    }

    private String decorate(PluginEvent event, String content, boolean first) {
        return first ? AiChatbotMentionOutbound.decorate(event, content) : AiChatbotMentionOutbound.strip(content);
    }

    private CompletionStage<Void> pause(int milliseconds) {
        if (milliseconds <= 0 || !active) return CompletableFuture.completedFuture(null);
        var completion = new CompletableFuture<Void>(); pauses.add(completion);
        try {
            clock.schedule(() -> { pauses.remove(completion); completion.complete(null); }, milliseconds, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            pauses.remove(completion); completion.complete(null);
        }
        return completion;
    }

    @Override public void close() {
        active = false; clock.shutdownNow();
        for (var pause : Set.copyOf(pauses)) pause.complete(null);
        pauses.clear();
    }

    private boolean official(PluginEvent event) {
        return event.nativeData() instanceof Map<?, ?> data && data.get("native_type") instanceof String type
                && (type.contains("MESSAGE_CREATE") || "INTERACTION_CREATE".equals(type));
    }
}
