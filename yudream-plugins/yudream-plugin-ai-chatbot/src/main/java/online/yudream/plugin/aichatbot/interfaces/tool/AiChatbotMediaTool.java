package online.yudream.plugin.aichatbot.interfaces.tool;

import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.plugin.aichatbot.application.service.AiChatbotMediaService;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class AiChatbotMediaTool implements PluginAiTool {
    public static final String STICKERS = "ai_chatbot.search_stickers";
    public static final String IMAGES = "ai_chatbot.search_images";
    public static final List<String> PUBLIC_RETRIEVAL_TOOLS = List.of("web.search", "web.fetch", "web.bilibili", "wiki.list_spaces", "wiki.search", "wiki.render", AiChatbotRecipeTool.NAME, "game_assistant.steam_query", "game_assistant.epic_free_games");
    public static final List<String> GUEST_TOOLS = List.of(STICKERS, IMAGES, AiChatbotKnowledgeTool.NAME, AiChatbotHistoryTool.NAME, AiChatbotLifeStateTool.NAME, "game_assistant.steam_query", "game_assistant.epic_free_games", "web.search", "web.fetch", "web.bilibili", "wiki.list_spaces", "wiki.search", "wiki.render", AiChatbotRecipeTool.NAME);
    public static List<String> guestTools(boolean publicRetrieval) {
        return publicRetrieval ? GUEST_TOOLS : GUEST_TOOLS.stream().filter(name -> !PUBLIC_RETRIEVAL_TOOLS.contains(name)).toList();
    }
    private final AiChatbotMediaService media;
    private final boolean external;
    public AiChatbotMediaTool(AiChatbotMediaService media, boolean external) { this.media = media; this.external = external; }
    @Override public PluginAiToolDescriptor descriptor() {
        return new PluginAiToolDescriptor(external ? IMAGES : STICKERS, external ? "搜索公开图片" : "检索当前群表情包",
                "按情绪、关键词或语境检索图片候选。表情可在庆祝、安慰、吐槽等适合的聊天中自主选择，无需用户明确请求。用返回的 token 生成 [[chat-image:token]] 才会发送；无匹配时不能编造。",
                "", PluginAiToolRisk.READ, false, Set.of("MENTION", "RANDOM", "CHAT"),
                Map.of("type", "object", "properties", Map.of("query", Map.of("type", "string", "description", "1–120字符的简短关键词")), "required", List.of("query"), "additionalProperties", false));
    }
    @Override public PluginAiToolResult execute(PluginAiExecutionContext context, PluginAiToolCall call) {
        Object query = call.arguments().get("query");
        return media.candidates(context, query instanceof String value ? value : "", external);
    }
}
