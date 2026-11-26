package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotMediaTool;
import org.junit.jupiter.api.Test;
import java.util.LinkedHashMap;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotWorkflowDefinitionTest {
    @Test void ordinaryChatHasOneModelNodeAndRetainsReadOnlyRetrieval() throws Exception {
        try (var input = getClass().getClassLoader().getResourceAsStream("agents/group-chatbot.json")) {
            var graph = new ObjectMapper().readTree(input);
            var nodes = new LinkedHashMap<String, JsonNode>();
            graph.path("nodes").forEach(node -> nodes.put(node.path("id").asText(), node.path("data")));
            assertEquals(java.util.Set.of("start", "chat-reply", "end"), nodes.keySet());
            var model = nodes.get("chat-reply");
            assertEquals("query", model.path("inputVariable").asText());
            assertEquals("AUTO", model.path("toolMode").asText());
            assertTrue(model.path("forwardImageAttachments").asBoolean());
            var tools = new ObjectMapper().convertValue(model.path("toolCodes"), List.class);
            assertTrue(tools.containsAll(List.of("wiki.search", "wiki.list_spaces", "web.search", "web.fetch", "ai_chatbot.read_group_history")));
            assertTrue(tools.containsAll(List.of("image.generate", "web.bilibili")));
            assertEquals(2, graph.path("edges").size());
            assertTrue(model.path("prompt").asText().contains("不额外调用模型分类"));
        }
    }

    @Test void publicWikiDiscoveryFollowsTheSameGroupSwitchAsPublicSearch() {
        assertTrue(AiChatbotMediaTool.guestTools(true).contains("wiki.list_spaces"));
        assertFalse(AiChatbotMediaTool.guestTools(false).contains("wiki.list_spaces"));
        assertFalse(AiChatbotMediaTool.guestTools(false).contains("wiki.search"));
    }
}
