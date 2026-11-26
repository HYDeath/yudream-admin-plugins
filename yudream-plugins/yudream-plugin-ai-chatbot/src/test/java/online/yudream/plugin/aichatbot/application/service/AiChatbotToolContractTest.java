package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.PluginAiExecutionContext;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotCurrentUserTool;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotKnowledgeTool;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotMediaTool;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotLifeStateTool;
import org.junit.jupiter.api.Test;

import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotToolContractTest {
    @Test void naturalChatCanDiscoverMediaKnowledgeAndLifeStateThroughHostTriggerFiltering() {
        var context = new PluginAiExecutionContext(null, "qq", "connection", "group", "message", "CHAT", "trace",
                List.of(), AiChatbotMediaTool.GUEST_TOOLS);
        var descriptors = List.of(new AiChatbotMediaTool(null, false).descriptor(),
                new AiChatbotMediaTool(null, true).descriptor(), new AiChatbotKnowledgeTool(null).descriptor(),
                new AiChatbotLifeStateTool(null).descriptor());
        assertEquals(4, descriptors.stream().filter(tool -> context.allowsTool(tool.name())
                && context.hasPermission(tool.permissionCode()) && tool.allowedTriggers().contains(context.trigger())).count());
        assertFalse(context.allowsTool(AiChatbotCurrentUserTool.NAME));
    }
}
