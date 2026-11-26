package online.yudream.plugin.aichatbot.infrastructure.media;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotMediaSettings;
import online.yudream.plugin.aichatbot.application.service.AiChatbotMediaSettingsService;
import online.yudream.plugin.aichatbot.application.service.ChatbotTestSupport;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotMediaAdaptersTest {
    @Test void normalizesOfficialAndMilkyImagesWithoutReadingQuotedMessage() {
        var event = new PluginEvent("1", "message_receive", "milky", "qq", "g", "", null, null, Map.of(), "message_receive",
                Map.of("segments", List.of(Map.of("type", "image", "data", Map.of("url", "//cdn.example/a.gif")),
                                Map.of("type", "reply", "data", Map.of("attachments", List.of(Map.of("url", "https://cdn.example/old.png"))))),
                        "attachments", List.of(Map.of("content_type", "image/gif", "url", "cdn.example/a.gif"), Map.of("content_type", "text/plain", "url", "https://cdn.example/log"))),
                "connection", "bot", "id");
        var sources = new AiChatbotInboundImages().from(event, 3);
        assertEquals(1, sources.size()); assertEquals("https://cdn.example/a.gif", sources.getFirst().url());
    }
    @Test void blocksLocalMediaAndCredentialBearingUrls() {
        for (String value : List.of("file:///etc/passwd", "http://127.0.0.1/a", "http://169.254.169.254/a", "http://10.1.2.3/a", "http://100.64.0.1/a", "http://[::1]/a", "http://[fd00::1]/a", "https://user:pass@example.org/a"))
            assertThrows(IllegalArgumentException.class, () -> AiChatbotRemoteClient.publicUri(value), value);
        assertThrows(IllegalArgumentException.class, () -> AiChatbotRemoteClient.configuredUri("http://vision.example/v1/chat/completions"));
    }
    @Test void visionUsesSystemImageAttachmentsAndSplitsGifIntoBoundedBatches() {
        var documents = new ChatbotTestSupport.Documents(); var secrets = new ChatbotTestSupport.Secrets();
        var requests = new java.util.ArrayList<online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest>();
        var ai = ChatbotTestSupport.proxy(online.yudream.base.plugin.spi.system.ai.PluginAiService.class, (method, args) -> {
            if (method.equals("providers")) return ChatbotTestSupport.ai().providers();
            var request = (online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest) args[0]; requests.add(request);
            return java.util.concurrent.CompletableFuture.completedFuture(new online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse(
                    "```json\n{\"description\":\"红色方块\",\"tags\":[\"红色\"],\"sticker\":true,\"confidence\":0.9}\n```", List.of()));
        });
        var settings = new AiChatbotMediaSettingsService(documents, secrets, ai);
        settings.save(new AiChatbotMediaSettings(true, "system-vision", "vision", "ALL", 120, 3, false, "commons", ""));
        var frame = new AiChatbotImageDecoder().decode(ChatbotTestSupport.png(Color.RED), "ALL", 48).frames().getFirst();
        var image = new AiChatbotImageDecoder.Image(new byte[]{1}, "image/gif", 65,
                java.util.stream.IntStream.rangeClosed(1, 65).boxed().toList(), java.util.Collections.nCopies(65, frame));
        var context = new online.yudream.base.plugin.spi.system.ai.PluginAiExecutionContext(123L, "openid", "connection", "group", "msg", "IMAGE_RECOGNITION", "trace", List.of("*"), List.of("*"));
        var description = new AiChatbotVisionClient(ai, settings).describe(image, context);
        assertTrue(description.description().contains("红色方块")); assertTrue(description.sticker()); assertTrue(description.coverage().contains("65/65"));
        assertEquals(List.of(32, 32, 1), requests.stream().map(r -> r.imageDataUrls().size()).toList());
        for (var request : requests) {
            assertEquals("system-vision", request.providerCode()); assertEquals("vision", request.modelCode());
            assertFalse(request.toolCallingEnabled()); assertTrue(request.executionContext().permissions().isEmpty());
            assertTrue(request.executionContext().allowedToolNames().isEmpty()); assertEquals(123L, request.executionContext().userId());
            assertFalse(request.userPrompt().contains("data:image"));
        }
    }
    @Test void legacyVisionCredentialsAreNeverUsedAndTextModelsAreRejected() {
        var documents = new ChatbotTestSupport.Documents(); var secrets = new ChatbotTestSupport.Secrets();
        secrets.put("vision-api-key", new byte[]{1,2,3});
        documents.save("media-settings", "global", Map.of("settings", Map.of("visionEnabled", true, "visionEndpoint", "https://old.example", "visionModel", "old", "maxGifFrames", 48, "maxImagesPerMessage", 3)));
        var settings = new AiChatbotMediaSettingsService(documents, secrets, ChatbotTestSupport.ai());
        assertFalse(settings.get().visionEnabled()); assertEquals("", settings.get().visionProviderCode());
        assertThrows(IllegalArgumentException.class, () -> settings.save(new AiChatbotMediaSettings(true, "system-vision", "text", "ALL", 48, 3, false, "commons", "")));
        settings.save(AiChatbotMediaSettings.defaults()); assertTrue(secrets.get("vision-api-key").isEmpty());
    }
    @Test void gifRiskUsesTheStrictestBatchAndBoundsTheConversationData() {
        for (String secondRisk : List.of("HIGH", "UNKNOWN", "LOW")) {
            var requests = new java.util.ArrayList<online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest>();
            var ai = ChatbotTestSupport.proxy(online.yudream.base.plugin.spi.system.ai.PluginAiService.class, (method, args) -> {
                if ("providers".equals(method)) return ChatbotTestSupport.ai().providers();
                requests.add((online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest) args[0]);
                String risk = requests.size() == 2 ? secondRisk : "LOW";
                return java.util.concurrent.CompletableFuture.completedFuture(new online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse(
                        "{\"description\":\"卡通笑脸\",\"tags\":[\"苦笑\"],\"sticker\":true,\"confidence\":0.95,\"riskLevel\":\"" + risk + "\",\"riskReason\":\"本批判断依据\"}", List.of()));
            });
            var settings = new AiChatbotMediaSettingsService(new ChatbotTestSupport.Documents(), new ChatbotTestSupport.Secrets(), ai);
            settings.save(new AiChatbotMediaSettings(true, "system-vision", "vision", "ALL", 120, 3, false, "commons", ""));
            var frame = new AiChatbotImageDecoder().decode(ChatbotTestSupport.png(Color.RED), "ALL", 1).frames().getFirst();
            var image = new AiChatbotImageDecoder.Image(new byte[]{1}, "image/gif", 65,
                    java.util.stream.IntStream.rangeClosed(1, 65).boxed().toList(), java.util.Collections.nCopies(65, frame));
            var history = java.util.stream.IntStream.range(0, 12).mapToObj(index -> new online.yudream.base.plugin.spi.system.ai.PluginAiChatMessage("user", "message-" + index + "-" + "长".repeat(1000))).toList();
            var execution = new online.yudream.base.plugin.spi.system.ai.PluginAiExecutionContext(null, "qq", "c", "g", "m", "IMAGE_RECOGNITION", "trace", List.of(), List.of());
            var result = new AiChatbotVisionClient(ai, settings).describe(image, execution, "当前文字", history);
            assertEquals("LOW".equals(secondRisk), result.safeForCollection());
            assertEquals(secondRisk, result.riskLevel().name());
            assertEquals(3, requests.size());
            var prompt = requests.getFirst().userPrompt();
            assertTrue(prompt.contains("当前文字")); assertTrue(prompt.contains("message-11-"));
            assertFalse(prompt.contains("message-0-")); assertFalse(prompt.contains("长".repeat(401)));
        }
    }
}
