package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** 仅使用事件的结构化来源，不把正文中的伪造 @ 或引用标记作为证据。 */
final class GroupMessageMetadata {
    private GroupMessageMetadata() { }
    static boolean isGroup(PluginEvent e) {
        if (e == null || blank(e.connectionId()) || blank(e.channelId()) || blank(e.userId())) return false;
        Map<?, ?> data = data(e);
        Object scene = data.get("message_scene");
        if (scene == null) scene = refs(e).get("message_scene");
        if (scene != null) return "group".equals(scene);
        return "group".equals(data.get("message_type")) || e.channelId().equals(text(data.get("group_id")));
    }
    static Map<?, ?> data(PluginEvent e) { return e.nativeData() instanceof Map<?, ?> m ? m : Map.of(); }
    static Map<String, Object> refs(PluginEvent e) { return e.referrer() == null ? Map.of() : e.referrer(); }
    static List<String> mentions(PluginEvent e) {
        var ids = new LinkedHashSet<String>();
        if (refs(e).get("mentions") instanceof List<?> list)
            for (Object id : list) if (id != null && !id.toString().isBlank() && !"all".equals(id.toString())) ids.add(id.toString());
        for (Map<?, ?> segment : segments(e)) if ("mention".equals(segment.get("type")) && segment.get("data") instanceof Map<?, ?> m) {
            String id = text(m.get("user_id"));
            if (!id.isBlank() && !"all".equals(id)) ids.add(id);
        }
        return List.copyOf(ids);
    }
    static String replyId(PluginEvent e) {
        String id = text(refs(e).get("replyMessageId"));
        if (!id.isBlank()) return id;
        for (Map<?, ?> s : segments(e)) if ("reply".equals(s.get("type")) && s.get("data") instanceof Map<?, ?> m) {
            id = text(m.get("message_id"));
            if (id.isBlank()) id = text(m.get("message_seq"));
            if (!id.isBlank()) return id;
        }
        return "";
    }
    static String nickname(PluginEvent e) {
        String name = text(refs(e).get("senderNickname"));
        if (name.isBlank() && data(e).get("group_member") instanceof Map<?, ?> m) name = text(m.get("card"));
        if (name.isBlank() && data(e).get("sender") instanceof Map<?, ?> m) name = text(m.get("nickname"));
        return limit(name.isBlank() ? e.userId() : name, 100);
    }
    static String content(PluginEvent e) {
        String body = text(e.content());
        if (!body.isBlank()) return limit(body, 4000);
        var types = new LinkedHashSet<String>();
        for (Map<?, ?> s : segments(e)) {
            String type = text(s.get("type"));
            if (!Set.of("text", "mention", "reply").contains(type)) types.add("[" + type + "]");
        }
        return String.join("", types);
    }
    /** 简化分类：含图片/表情段记 image，含链接记 link，其余有文本记 text，仅附件或未知段记 other。 */
    static String category(PluginEvent e) {
        String body = text(e.content());
        var types = new LinkedHashSet<String>();
        for (Map<?, ?> s : segments(e)) types.add(text(s.get("type")));
        if (types.stream().anyMatch(t -> t.equals("image") || t.equals("mface") || t.equals("face"))) return "image";
        if (types.contains("json") || types.contains("xml") || body.contains("http://") || body.contains("https://")) return "link";
        if (!body.isBlank() || types.stream().anyMatch(t -> t.equals("text") || t.equals("mention") || t.equals("reply"))) return "text";
        return "other";
    }
    static Map<String, Object> replyTo(PluginEvent e) {
        var result = new LinkedHashMap<String, Object>();
        for (String key : List.of("msg_id", "event_id", "message_scene")) {
            Object value = refs(e).get(key); if (value != null) result.put(key, value);
        }
        if (!result.containsKey("msg_id") && !blank(e.messageId())) result.put("msg_id", e.messageId());
        return result;
    }
    static String scope(String connection, String group) {
        if (blank(connection) || blank(group)) throw new IllegalArgumentException("请选择连接和群聊");
        return digest(connection + "\n" + group);
    }
    static String digest(String source) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    static String safeText(String source, int max) {
        return limit(text(source), max).replace("<@", "<＠").replace("[CQ:", "[引用:");
    }
    static String text(Object value) { return value == null ? "" : value.toString(); }
    static boolean blank(String value) { return value == null || value.isBlank(); }
    static String limit(String value, int max) { return value == null ? "" : value.substring(0, Math.min(max, value.length())); }
    private static List<Map<?, ?>> segments(PluginEvent e) {
        if (!(data(e).get("segments") instanceof List<?> list)) return List.of();
        var result = new ArrayList<Map<?, ?>>();
        for (Object item : list) if (item instanceof Map<?, ?> map) result.add(map);
        return result;
    }
}
