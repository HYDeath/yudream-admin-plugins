package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.messaging.*;
import online.yudream.plugin.qqbotautomation.application.dto.AutomationPolicy;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** 举报与风险提醒采用相同的策略收件人；跨群发送不携带源群的回复凭据。 */
public class GroupNotificationService implements AutoCloseable {
    private final FrameworkServices framework;
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    public GroupNotificationService(FrameworkServices framework) { this.framework = framework; }

    public CompletableFuture<List<Delivery>> send(AutomationPolicy policy, PluginEvent source, String body) {
        if (closed) return CompletableFuture.failedFuture(new CancellationException("插件已停用"));
        String safeBody = GroupMessageMetadata.safeText(body, 1800);
        var futures = new ArrayList<CompletableFuture<Delivery>>();
        if (policy.riskAlertGroup() && !GroupMessageMetadata.blank(policy.riskAlertGroupChannelId()))
            futures.add(deliver("群 " + policy.riskAlertGroupChannelId(), () -> framework.messaging().send(
                    new PluginMessageRequest(policy.connectionId(), source.platform(), source.selfId(), policy.riskAlertGroupChannelId(),
                            new PluginMessageContent(PluginMessageContent.Type.TEXT, safeBody, List.of(),
                                    policy.riskAlertGroupChannelId().equals(source.channelId()) ? GroupMessageMetadata.replyTo(source) : Map.of())))));
        if (policy.riskAlertAdmin() && policy.riskAlertAdminUserIds() != null)
            for (String user : new LinkedHashSet<>(policy.riskAlertAdminUserIds()))
                futures.add(deliver("系统用户 " + user, () -> framework.messaging().sendDirectToBoundUser(user,
                        new PluginMessageContent(PluginMessageContent.Type.TEXT, safeBody, List.of(), Map.of()))));
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> futures.stream().map(CompletableFuture::join).toList());
    }
    private CompletableFuture<Delivery> deliver(String recipient, Supplier<CompletionStage<PluginMessageResult>> action) {
        if (closed) return CompletableFuture.failedFuture(new CancellationException("插件已停用"));
        try {
            var f = action.get().toCompletableFuture(); pending.add(f);
            return f.orTimeout(20, TimeUnit.SECONDS).handle((result, error) -> {
                pending.remove(f);
                boolean ok = error == null && result != null && !result.degraded() && !result.messageIds().isEmpty();
                return new Delivery(recipient, ok, ok ? "已交付" : "未交付，请检查连接、收件人绑定和平台发送权限");
            });
        } catch (RuntimeException e) { return CompletableFuture.completedFuture(new Delivery(recipient, false, "发送请求失败")); }
    }
    @Override public void close() { closed = true; pending.forEach(f -> f.cancel(true)); pending.clear(); }
    public record Delivery(String recipient, boolean success, String message) {
        public Map<String, Object> toDocument() { return Map.of("recipient", recipient, "success", success, "message", message); }
    }
}
