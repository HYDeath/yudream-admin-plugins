package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 群消息是否明确 @ 了机器人；判断口径与「QQ 群自动化」一致：@ 别人、@全体、手打「@名字」都不算。 */
final class BotMention {
    private static final Pattern TAG = Pattern.compile("<@!?([^<>\\s]+)>");
    private static final Set<String> EVERYONE = Set.of("everyone", "all", "here");

    private BotMention() { }

    static boolean mentioned(PluginEvent event) {
        Map<?, ?> refs = event.referrer() == null ? Map.of() : event.referrer();
        Map<?, ?> data = event.nativeData() instanceof Map<?, ?> map ? map : Map.of();
        String self = text(event.selfId());
        List<String> mentions = refs.get("mentions") instanceof List<?> list ? list.stream().map(BotMention::text).toList() : List.of();
        boolean flagged = truthy(refs.get("mentionSelf")) || truthy(data.get("mention_self")) || !self.isEmpty() && mentions.contains(self);
        var tags = TAG.matcher(text(data.get("raw_message"))).results().map(match -> match.group(1)).toList();
        return switch (text(data.get("native_type"))) {
            // 平台只在 @ 机器人时投递该事件；若原文只有 @全体 则排除
            case "GROUP_AT_MESSAGE_CREATE", "AT_MESSAGE_CREATE" -> tags.isEmpty() || !tags.stream().allMatch(BotMention::everyone);
            // 全量群消息：宿主会把手打的「@机器人名」也标成 mention_self，因此还要求原文带有指向机器人的提及标签
            case "GROUP_MESSAGE_CREATE", "MESSAGE_CREATE" -> {
                var others = new HashSet<>(mentions);
                others.remove(self);
                yield flagged && tags.stream().anyMatch(id -> !everyone(id) && !others.contains(id));
            }
            default -> flagged;
        };
    }

    private static boolean everyone(String id) { return EVERYONE.contains(id.toLowerCase(Locale.ROOT)); }
    private static boolean truthy(Object value) { return "true".equalsIgnoreCase(text(value)); }
    private static String text(Object value) { return value == null ? "" : String.valueOf(value).trim(); }
}
