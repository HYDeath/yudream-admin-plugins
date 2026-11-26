package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.*;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

/** 搜索只查询当前群；“谁 @ 我”的身份固定取事件发送者。 */
public class CommunityCommandService implements AutoCloseable {
    private final FrameworkServices framework;
    private final GroupMessageArchiveService archive;
    private final GroupReportService reports;
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> searches = new LinkedHashMap<>();
    private volatile boolean closed;
    private static final PluginLogger LOG = PluginLogger.of(CommunityCommandService.class);
    public CommunityCommandService(FrameworkServices framework, GroupMessageArchiveService archive, GroupReportService reports) {
        this.framework = framework; this.archive = archive; this.reports = reports;
    }

    public void observe(PluginEvent event) {
        if (closed || event == null) return;
        // 撤回事件不携带原正文，由留存库按消息 ID/序号补标记；原文保持可溯源。
        if (Set.of("group_message_recall", "message_recall", "friend_message_recall").contains(event.type())) {
            archive.observeRecall(event); return;
        }
        if (!GroupMessageMetadata.isGroup(event)) return;
        String content = GroupMessageMetadata.text(event.content()).strip();
        if (Set.of("谁at我", "谁AT我", "谁艾特我", "谁@我").contains(content)) {
            handle(new PluginCommandContext(event, "谁at我", List.of(), null)); return;
        }
        archive.observe(event);
    }
    public void handle(PluginCommandContext command) {
        if (closed) return;
        PluginEvent e = command.event();
        try {
            if (!GroupMessageMetadata.isGroup(e)) throw new IllegalArgumentException("请在需要查询或处理消息的群内使用");
            switch (command.command()) {
                case "搜消息", "谁at我", "谁艾特我", "谁@我" -> search(command);
                case "举报", "举办" -> finish(e, reports.submit(e, String.join(" ", command.arguments())), row -> {
                    String state = row.get("status").toString();
                    String notification = ((Map<?, ?>) row.get("notification")).get("status").toString();
                    return "举报已记录，编号：" + row.get("id") + "。"
                            + (!"PENDING".equals(state) ? "该记录已处理。" : "SENT".equals(notification) ? "已通知配置的管理员。"
                            : "PARTIAL".equals(notification) ? "部分通知已交付，详情可在后台查看。"
                            : "请管理员到后台查看；通知" + ("NO_TARGET".equals(notification) ? "对象尚未配置。" : "尚未交付。"));
                });
                case "处理举报", "撤销警告", "警告" -> review(command);
                default -> throw new IllegalArgumentException("不支持的群消息指令");
            }
        } catch (RuntimeException error) { fail(e, error); }
    }
    private void search(PluginCommandContext command) {
        PluginEvent e = command.event();
        String key = GroupMessageMetadata.scope(e.connectionId(), e.channelId()) + ":" + e.userId();
        synchronized (searches) {
            long now = System.currentTimeMillis();
            searches.entrySet().removeIf(m -> now - m.getValue() > 60_000);
            if (now - searches.getOrDefault(key, 0L) < 3000) throw new IllegalArgumentException("搜索操作较频繁，请稍等 3 秒");
            if (searches.size() > 5000) throw new IllegalArgumentException("搜索请求较多，请稍后重试");
            searches.put(key, now);
        }
        var args = new ArrayList<>(command.arguments());
        int page = 1;
        if (!args.isEmpty() && args.getLast().matches("页[:：][1-9][0-9]{0,2}")) page = Integer.parseInt(args.removeLast().substring(2));
        boolean mine = !"搜消息".equals(command.command());
        var senders = new ArrayList<>(GroupMessageMetadata.mentions(e).stream().filter(id -> !id.equals(e.selfId())).toList());
        if (!mine && senders.size() > 1) throw new IllegalArgumentException("每次只能筛选一位发送者");
        args.removeIf(arg -> senders.stream().anyMatch(id -> arg.equals("<@" + id + ">") || arg.equals("<@!" + id + ">") || arg.equals("[@" + id + "]") || arg.equals("@" + id)));
        String keyword = String.join(" ", args).strip();
        if (!mine && keyword.isBlank() && senders.isEmpty()) throw new IllegalArgumentException("用法：/搜消息 关键词；可附带 @成员 筛选发送者，末尾加「页:2」翻页");
        var result = archive.search(e.connectionId(), e.channelId(), keyword, !mine && !senders.isEmpty() ? senders.getFirst() : "",
                mine ? e.userId() : "", page, 5);
        var text = new StringBuilder(mine ? "本群直接 @ 你的消息" : "本群消息搜索");
        text.append("：共 ").append(result.total()).append(" 条，第 ").append(page).append(" 页。");
        for (var row : result.records()) {
            String time = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())
                    .format(Instant.ofEpochMilli(GroupMessageArchiveService.number(row, "receivedAt")));
            text.append("\n\n").append(time).append(" · ").append(GroupMessageMetadata.safeText(row.get("senderName").toString(), 60))
                    .append("\n").append(GroupMessageMetadata.safeText(row.get("content").toString(), 180));
        }
        if (result.records().isEmpty()) text.append("\n没有找到匹配消息。");
        text.append("\n仅检索本群已接收、仍在保留期内的最近 5000 条消息。");
        if (result.total() > (long) page * 5) text.append("\n可在指令末尾加「页:").append(page + 1).append("」查看下一页。");
        reply(e, text.toString());
    }
    private void review(PluginCommandContext c) {
        if (c.userId() == null) throw new IllegalArgumentException("请绑定具有群自动化管理权限的系统账号");
        var e = c.event(); var args = new ArrayList<>(c.arguments());
        if ("警告".equals(c.command())) {
            String note = String.join(" ", args);
            finish(e, reports.submit(e, note).thenCompose(row -> reports.review(e.connectionId(), e.channelId(), row.get("id").toString(), "CONFIRM", note, c.userId().toString())),
                    row -> "已确认警告，编号：" + row.get("id") + "。" + ((Map<?, ?>) row.get("action")).get("message"));
            return;
        }
        if (args.isEmpty()) throw new IllegalArgumentException("用法：/处理举报 编号 确认或驳回 原因；/撤销警告 编号 原因");
        String id = args.removeFirst(), action = "REVOKE";
        if ("处理举报".equals(c.command())) {
            if (args.isEmpty()) throw new IllegalArgumentException("请填写确认或驳回及原因");
            action = switch (args.removeFirst()) { case "确认" -> "CONFIRM"; case "驳回" -> "DISMISS"; default -> throw new IllegalArgumentException("处理动作只能为确认或驳回"); };
        }
        finish(e, reports.review(e.connectionId(), e.channelId(), id, action, String.join(" ", args), c.userId().toString()),
                row -> "处理结果：" + row.get("status") + "，编号：" + row.get("id") + "。"
                        + ((Map<?, ?>) row.get("action")).get("message") + ("REVOKED".equals(row.get("status")) ? "撤销记录不会自动解除已经执行的禁言或恢复群成员。" : ""));
    }
    private void finish(PluginEvent e, CompletionStage<Map<String, Object>> stage, java.util.function.Function<Map<String, Object>, String> text) {
        var f = stage.toCompletableFuture(); pending.add(f);
        f.whenComplete((row, error) -> { pending.remove(f); if (closed) return; if (error == null) reply(e, text.apply(row)); else fail(e, error); });
    }
    private void fail(PluginEvent e, Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        if (error instanceof CancellationException) return;
        if (error instanceof IllegalArgumentException) reply(e, error.getMessage());
        else { LOG.warn("群消息与举报", "指令处理失败", error); reply(e, "处理失败，请稍后重试；管理员可查看群消息与举报日志。"); }
    }
    private void reply(PluginEvent e, String text) {
        if (closed) return;
        try {
            var f = framework.messaging().send(new PluginMessageRequest(e.connectionId(), e.platform(), e.selfId(), e.channelId(),
                    new PluginMessageContent(PluginMessageContent.Type.TEXT, GroupMessageMetadata.safeText(text, 1900), List.of(), GroupMessageMetadata.replyTo(e)))).toCompletableFuture();
            pending.add(f); f.orTimeout(20, TimeUnit.SECONDS).whenComplete((result, error) -> {
                pending.remove(f);
                if (!closed && (error != null || result == null || result.degraded() || result.messageIds().isEmpty())) LOG.warn("群消息与举报", "指令回复未交付");
            });
        } catch (RuntimeException error) { LOG.warn("群消息与举报", "回复请求失败", error); }
    }
    @Override public void close() { closed = true; pending.forEach(f -> f.cancel(true)); pending.clear(); synchronized (searches) { searches.clear(); } }
}
