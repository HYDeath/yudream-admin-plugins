package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.plugin.qqbotautomation.application.dto.AutomationPolicy;

import java.util.*;
import java.util.concurrent.*;

/** 只读取生效策略与官方群管理能力，不发送消息或执行审批、禁言。 */
public class GroupDiagnosticsService implements AutoCloseable {
    private final AutomationPolicyService policies;
    private final FrameworkServices framework;
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private boolean closed;

    public GroupDiagnosticsService(AutomationPolicyService policies, FrameworkServices framework) {
        this.policies = policies; this.framework = framework;
    }

    public synchronized CompletableFuture<Result> inspect(String connectionId, String channelId) {
        if (closed) throw new IllegalStateException("插件已停用");
        var connection = framework.messaging().connections().stream().filter(item -> connectionId.equals(item.id())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("请选择有效的消息连接"));
        var policy = policies.resolve(connectionId, channelId);
        var issues = new ArrayList<String>();
        if (!policy.enabled()) issues.add("本群的自动化总开关已关闭。");
        if (!policy.joinVerificationEnabled()) issues.add("入群验证未开启。");
        if (!policy.riskMonitorEnabled()) issues.add("风险监测未开启，群消息不会送检。");
        if (!policy.riskMuteEnabled()) issues.add("自动禁言未开启。");
        if (!policy.muteCommandEnabled()) issues.add("禁言指令未开启。");
        if (!"official".equals(connection.protocol())) {
            issues.add("Milky 请确认机器人为群管理员，并在系统日志中检查入群验证与风险监测记录。");
            return CompletableFuture.completedFuture(new Result(policy, connection.protocol(), "未检查", "未检查", false, List.copyOf(issues)));
        }
        var state = read(connectionId, "get_group_bot_state", channelId);
        var requests = read(connectionId, "get_group_join_requests", channelId);
        return state.thenCombine(requests, (bot, joins) -> {
            var notes = new ArrayList<>(issues);
            String role = Objects.toString(bot.data.get("member_role"), "未知");
            String receive = Objects.toString(bot.data.get("recv_msg_setting"), "未知");
            if (!bot.success) notes.add("读取机器人群内状态失败：" + bot.error);
            else if (!Set.of("admin", "owner").contains(role)) notes.add("机器人在群内的身份为「" + role + "」，请先在 QQ 群中将机器人设为管理员，才能禁言和审批入群。");
            if (bot.success && !"all".equals(receive)) notes.add("机器人当前未接收全部群消息，风险监测只能检查实际收到的消息；请在 QQ 群机器人设置中允许接收全部消息。");
            if (!joins.success) notes.add("入群申请列表不可读：" + joins.error + "；请检查机器人群管理员身份和开放平台接口权限。");
            if (policy.joinVerificationEnabled()) notes.add("入群审核还依赖 GROUP_JOIN_REQUEST 事件；可在系统日志的 QQ 群管理分类确认是否收到申请。");
            return new Result(policy, connection.protocol(), role, receive, joins.success, List.copyOf(notes));
        });
    }

    private CompletableFuture<Check> read(String connectionId, String method, String channelId) {
        try {
            var future = framework.messagingRaw().invoke(connectionId, method, Map.of("group_id", channelId)).toCompletableFuture();
            pending.add(future);
            return future.orTimeout(12, TimeUnit.SECONDS).handle((data, error) -> {
                pending.remove(future);
                if (error != null) {
                    Throwable cause = error;
                    while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
                    String message = cause instanceof TimeoutException ? "接口响应超时" : "接口调用失败（" + cause.getClass().getSimpleName() + "）";
                    return new Check(Map.of(), false, message);
                }
                return new Check(data == null ? Map.of() : data, true, "");
            });
        } catch (RuntimeException error) { return CompletableFuture.completedFuture(new Check(Map.of(), false, "接口调用失败（" + error.getClass().getSimpleName() + "）")); }
    }

    @Override public synchronized void close() {
        closed = true; for (var future : pending) future.cancel(true); pending.clear();
    }

    public record Result(AutomationPolicy policy, String protocol, String botRole, String receiveMessages,
                         boolean joinRequestsReadable, List<String> issues) { }
    private record Check(Map<String, Object> data, boolean success, String error) { }
}
