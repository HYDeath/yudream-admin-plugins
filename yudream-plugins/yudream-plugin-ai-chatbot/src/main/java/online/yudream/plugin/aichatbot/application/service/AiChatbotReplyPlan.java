package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/** 新 Agent 输出消息列表；自定义旧 Agent 的纯文本输出仍作为一条消息处理。 */
record AiChatbotReplyPlan(List<String> messages) {
    private static final ObjectMapper JSON = new ObjectMapper();

    static AiChatbotReplyPlan parse(String content, int limit) {
        if (content == null || content.isBlank() || AiChatbotReplyControl.silent(content)) return new AiChatbotReplyPlan(List.of());
        String text = content.strip();
        if (text.startsWith("```json") && text.endsWith("```")) text = text.substring(7, text.length() - 3).strip();
        JsonNode root = extractPlan(text);
        if (root == null || (!root.has("messages") && !root.has("reply")))
            return new AiChatbotReplyPlan(List.of(AiChatbotChatContext.clip(content, 4000)));
        if (root.has("reply") && !root.get("reply").isBoolean()) throw new IllegalArgumentException("reply 必须是布尔值");
        if (root.has("reply") && !root.get("reply").booleanValue()) return new AiChatbotReplyPlan(List.of());
        if (!root.path("messages").isArray()) throw new IllegalArgumentException("messages 必须是字符串数组");
        var messages = new ArrayList<String>();
        int remaining = 12000;
        for (var message : root.get("messages")) {
            if (!message.isTextual()) throw new IllegalArgumentException("消息计划只能包含文字和受支持的配图标记");
            String value = message.textValue().strip();
            if (value.isBlank() || AiChatbotReplyControl.silent(value)) continue;
            if (messages.size() >= limit || remaining <= 0) break;
            String safe = AiChatbotChatContext.clip(value, Math.min(4000, remaining));
            messages.add(safe); remaining -= safe.length();
        }
        return new AiChatbotReplyPlan(List.copyOf(messages));
    }

    /** 接受模型偶尔夹带的检索说明，但只发送最后一份完整消息计划，绝不下发协议 JSON。 */
    private static JsonNode extractPlan(String text) {
        JsonNode selected = null;
        for (int start = 0; start < text.length(); start++) {
            if (text.charAt(start) != '{') continue;
            int depth = 0, end = -1;
            boolean quoted = false, escaped = false;
            for (int i = start; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (quoted) {
                    if (escaped) escaped = false;
                    else if (ch == '\\') escaped = true;
                    else if (ch == '"') quoted = false;
                } else if (ch == '"') quoted = true;
                else if (ch == '{') depth++;
                else if (ch == '}' && --depth == 0) { end = i; break; }
            }
            String candidate = text.substring(start, end < 0 ? text.length() : end + 1);
            try {
                var node = JSON.readTree(candidate);
                if (node != null && node.isObject() && (node.has("messages") || node.has("reply"))) selected = node;
            } catch (Exception error) {
                if (candidate.matches("(?s).*\"(?:messages|reply)\"\\s*:.*"))
                    throw new IllegalArgumentException("AI 消息计划不是完整 JSON", error);
            }
            if (end >= 0) start = end;
        }
        if (selected == null && text.matches("(?s).*\"(?:messages|reply)\"\\s*:.*"))
            throw new IllegalArgumentException("AI 消息计划无法解析");
        return selected;
    }

    static String prompt(int limit) {
        return " 最终只输出一份 JSON，前后不加检索说明、思考过程、Markdown 围栏或其他文字：{\"messages\":[\"你要发的第一条\",\"可选的第二条\"]}。只写你自己的发言，"
                + "不能续写聊天记录、扮演群友或编造他人台词。允许只发一条，也可自然分成最多 " + limit
                + " 条短消息，但整轮合计不超过 5 句话；能自然说完的就合并成一条，不要为了分条而拆句，也不要把一句话切碎刷屏。"
                + "只有话题明显切换、需要喘口气或单独发表情时才分条。图片标记保留在对应字符串里。"
                + "选择沉默时输出 {\"messages\":[]} 或 [[NO_REPLY]]，不得解释沉默原因。";
    }
}
