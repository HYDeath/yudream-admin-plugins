package online.yudream.plugin.qqbotautomation.application.service;

import java.lang.reflect.InvocationTargetException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;

/**
 * 入群申请的官网核对：交给 qqrobot 判断（验证码、官网审核、账号归属），本类只取出申请人填写的内容。
 * 可选 provider 每次动态解析，禁用或重载后不保留旧服务引用；查不到一律返回 UNAVAILABLE，由调用方重试，不放行。
 */
public final class WebsiteAdmissionService implements java.util.function.Function<PluginEvent, WebsiteAdmissionService.Verdict> {
    private static final String API = "online.yudream.plugin.qqrobot.api.QqJoinAdmissionApi";

    /** IGNORED：留给群管理员，reason 为空是该群没有在 QQ 机器人里启用，不为空是该群只通过不拒绝；UNAVAILABLE：暂时查不到。 */
    public enum Outcome { APPROVE, REJECT, IGNORED, UNAVAILABLE }
    public record Verdict(Outcome outcome, String reason) {
        static final Verdict UNAVAILABLE = new Verdict(Outcome.UNAVAILABLE, "");
    }

    private final PluginContext context;

    public WebsiteAdmissionService(PluginContext context) { this.context = context; }

    @Override
    public Verdict apply(PluginEvent event) {
        try {
            if (!context.dependencyAvailable("qqrobot")) return unavailable("qqrobot 未启用", null);
            Class<?> type = Class.forName(API, false, WebsiteAdmissionService.class.getClassLoader());
            Object provider = context.service("qqrobot", type).orElse(null);
            if (provider == null) return unavailable("qqrobot 未提供入群核对", null);
            Map<String, Object> referrer = event.referrer() == null ? Map.of() : event.referrer();
            String protocol = String.valueOf(referrer.getOrDefault("protocol", "milky"));
            var identity = new PluginMessagingIdentity(protocol, "official".equals(protocol) ? "member_openid" : "qq",
                    event.userId(), String.valueOf(referrer.getOrDefault("appId", "")), event.channelId(), event.connectionId());
            Object result = type.getMethod("decide", PluginMessagingIdentity.class, String.class, List.class, long.class, String.class)
                    .invoke(provider, identity, nickname(event), answers(event), appliedAt(event), union(event));
            if (!(result instanceof Map<?, ?> map)) return unavailable("返回内容无效", null);
            return new Verdict(Outcome.valueOf(String.valueOf(map.get("outcome"))), String.valueOf(map.get("reason")));
        } catch (InvocationTargetException error) {
            return unavailable("查询失败", error.getCause());
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            return unavailable("查询失败", error);
        }
    }

    private static Verdict unavailable(String why, Throwable error) {
        System.getLogger("qqbot-automation").log(System.Logger.Level.WARNING, "入群核对暂不可用：" + why
                + (error == null ? "" : "（" + error.getClass().getSimpleName() + "）"));
        return Verdict.UNAVAILABLE;
    }

    /** 申请人自己填写的内容：验证消息或各题答案。题目由群主设置，不参与匹配。 */
    static List<String> answers(PluginEvent event) {
        List<String> result = new ArrayList<>();
        if (nativeValue(event, "verify_info") instanceof Map<?, ?> info) {
            if (info.get("verify_message") != null) result.add(String.valueOf(info.get("verify_message")));
            if (info.get("review_qa_list") instanceof List<?> list) {
                for (Object item : list) if (item instanceof Map<?, ?> qa && qa.get("answer") != null) result.add(String.valueOf(qa.get("answer")));
            }
            return result;
        }
        Object comment = nativeValue(event, "comment");
        String text = comment != null ? String.valueOf(comment) : event.content();
        if (text == null || text.isBlank()) return result;
        // Milky 把题目与答案拼在一起：「问题：…\n答案：…」，只取答案
        int answer = Math.max(text.lastIndexOf("答案："), text.lastIndexOf("答案:"));
        result.add(answer >= 0 ? text.substring(answer + 3) : text);
        return result;
    }

    private static String union(PluginEvent event) {
        Object value = nativeValue(event, "union_openid");
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String nickname(PluginEvent event) {
        Object name = nativeValue(event, "username");
        return name == null ? "" : String.valueOf(name);
    }

    private static long appliedAt(PluginEvent event) {
        Object value = nativeValue(event, "apply_at");
        if (value != null) {
            try {
                return OffsetDateTime.parse(String.valueOf(value)).toInstant().toEpochMilli();
            } catch (DateTimeParseException ignored) {
                // 用事件时间
            }
        }
        try {
            long seconds = Long.parseLong(event.sequence());
            if (seconds >= 1_000_000_000L && seconds < 100_000_000_000L) return seconds * 1000;
        } catch (NumberFormatException ignored) {
            // 用当前时间
        }
        return System.currentTimeMillis();
    }

    static Object nativeValue(PluginEvent event, String key) {
        if (!(event.nativeData() instanceof Map<?, ?> data)) return null;
        Object value = data.get(key);
        if (value != null) return value;
        return data.get("native") instanceof Map<?, ?> nested ? nested.get(key) : null;
    }
}
