package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 判断群消息是否明确 @ 了机器人本身，作为调用 AI 前的唯一依据。
 * 只看事件里的结构化提及；@ 别人、@全体、手打「@名字」、仅引用机器人消息都不算。
 */
final class BotMention {
    private static final Pattern TAG = Pattern.compile("<@!?([^<>\\s]+)>");
    private static final Set<String> EVERYONE = Set.of("everyone", "all", "here");

    private BotMention() { }

    static boolean mentioned(PluginEvent event) {
        if (event == null) return false;
        Map<?, ?> refs = event.referrer() == null ? Map.of() : event.referrer();
        Map<?, ?> data = event.nativeData() instanceof Map<?, ?> map ? map : Map.of();
        String self = text(event.selfId());
        List<String> mentions = refs.get("mentions") instanceof List<?> list ? list.stream().map(BotMention::text).toList() : List.of();
        boolean flagged = truthy(refs.get("mentionSelf")) || truthy(data.get("mention_self")) || !self.isEmpty() && mentions.contains(self);
        return switch (text(data.get("native_type"))) {
            // 官方单聊本来就是对机器人说话。
            case "C2C_MESSAGE_CREATE", "DIRECT_MESSAGE_CREATE" -> true;
            // 点按钮不是 @；按钮对应的固定指令由指令分发处理，不经过这里。
            case "INTERACTION_CREATE" -> privateScene(refs, data);
            // 平台只在 @ 机器人时投递该事件；若原文只有 @全体 则排除。
            case "GROUP_AT_MESSAGE_CREATE", "AT_MESSAGE_CREATE" -> !onlyEveryone(text(data.get("raw_message")));
            // 全量群消息：宿主会把手打的「@机器人名」也标成 mention_self，因此还要求原文带有指向机器人的提及标签。
            case "GROUP_MESSAGE_CREATE", "MESSAGE_CREATE" -> flagged && tagsBot(text(data.get("raw_message")), mentions, self);
            // Milky / OneBot：宿主只从 mention 段生成 mentions。
            default -> flagged;
        };
    }

    private static boolean tagsBot(String raw, List<String> mentions, String self) {
        var others = new HashSet<>(mentions);
        others.remove(self);
        return TAG.matcher(raw).results().map(match -> match.group(1))
                .anyMatch(id -> !EVERYONE.contains(id.toLowerCase(java.util.Locale.ROOT)) && !others.contains(id));
    }

    private static boolean onlyEveryone(String raw) {
        var tags = TAG.matcher(raw).results().map(match -> match.group(1).toLowerCase(java.util.Locale.ROOT)).toList();
        return !tags.isEmpty() && EVERYONE.containsAll(tags);
    }

    private static boolean privateScene(Map<?, ?> refs, Map<?, ?> data) {
        String scene = text(refs.get("message_scene") == null ? data.get("message_scene") : refs.get("message_scene"));
        return Set.of("friend", "private", "dm").contains(scene.toLowerCase(java.util.Locale.ROOT));
    }

    private static boolean truthy(Object value) { return "true".equalsIgnoreCase(text(value)); }
    private static String text(Object value) { return value == null ? "" : String.valueOf(value).trim(); }
}
