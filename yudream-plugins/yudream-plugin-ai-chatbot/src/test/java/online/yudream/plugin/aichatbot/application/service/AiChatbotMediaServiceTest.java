package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.PluginAiExecutionContext;
import online.yudream.base.plugin.spi.system.ai.PluginAiToolResult;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotMediaSettings;
import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotImageDecoder;
import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotMediaServiceTest {
    @Test void sendsOnlyTokensFromCurrentScopeAndRechecksStickerApproval() {
        var documents = new ChatbotTestSupport.Documents(); var policies = new AiChatbotPolicyService(documents);
        var stickers = new AiChatbotStickerService(documents, new ChatbotTestSupport.Files());
        var image = new AiChatbotImageDecoder().decode(ChatbotTestSupport.png(Color.RED), "ALL", 1);
        var sticker = stickers.add(image, "谢谢", "感谢", List.of("谢谢"), "1/1", "connection", "group", "UPLOAD", true);
        try (var remote = new AiChatbotRemoteClient()) {
            var service = new AiChatbotMediaService(new AiChatbotMediaSettingsService(documents, new ChatbotTestSupport.Secrets(), ChatbotTestSupport.ai()), policies, stickers, remote, null, ChatbotTestSupport.ai());
            var context = new PluginAiExecutionContext(null, "qq", "connection", "group", "msg", "MENTION", "trace", List.of(), List.of());
            var result = service.candidates(context, "谢谢", false);
            String token = "sticker:" + sticker.id();
            var message = new AiChatbotWikiService.WikiRichMessage("[[chat-image:" + token + "]]", List.of(), 0);
            var event = event("group"); var policy = ChatbotTestSupport.policy(Map.of());
            assertEquals(1, service.enrich(event, policy, message, List.of(result)).attachments().size());
            assertEquals(0, service.enrich(event("other"), policy, message, List.of(result)).attachments().size());
            assertEquals(0, service.enrich(event, policy, message, List.of()).attachments().size());
            stickers.update(sticker.id(), sticker.name(), sticker.description(), sticker.tags(), false);
            var disabled = service.enrich(event, policy, message, List.of(result));
            assertEquals(0, disabled.attachments().size()); assertTrue(disabled.content().contains("图片加载失败"));
        }
    }
    @Test void commonsSearchProducesDownloadableImagesAndPreservesAttribution() {
        var documents = new ChatbotTestSupport.Documents(); var policies = new AiChatbotPolicyService(documents);
        var policy = ChatbotTestSupport.policy(Map.of("media", Map.of("recognizeImages", true, "collectStickers", false, "stickerReplies", true, "imageSearch", true)));
        policies.save(policy);
        var settings = new AiChatbotMediaSettingsService(documents, new ChatbotTestSupport.Secrets(), ChatbotTestSupport.ai());
        settings.save(new AiChatbotMediaSettings(false, "", "", "ALL", 48, 3, true, "commons", ""));
        try (var remote = new AiChatbotRemoteClient() {
            @Override public com.fasterxml.jackson.databind.JsonNode getJson(String url) {
                assertTrue(url.startsWith("https://commons.wikimedia.org/w/api.php?"));
                var info = Map.of("mime", "image/png", "url", "https://upload.wikimedia.org/red.png",
                        "descriptionurl", "https://commons.wikimedia.org/wiki/File:Red.png",
                        "extmetadata", Map.of("LicenseShortName", Map.of("value", "CC BY-SA")));
                return ChatbotTestSupport.JSON.valueToTree(Map.of("query", Map.of("pages", Map.of("1",
                        Map.of("title", "File:Red.png", "imageinfo", List.of(info))))));
            }
            @Override public byte[] image(String url) { assertEquals("https://upload.wikimedia.org/red.png", url); return ChatbotTestSupport.png(Color.RED); }
        }) {
            var service = new AiChatbotMediaService(settings, policies, new AiChatbotStickerService(documents, new ChatbotTestSupport.Files()), remote, null, ChatbotTestSupport.ai());
            var context = new PluginAiExecutionContext(null, "qq", "connection", "group", "msg", "MENTION", "trace", List.of(), List.of());
            PluginAiToolResult result = service.candidates(context, "red", true);
            var candidate = (Map<?, ?>) ((List<?>) result.payload().get("candidates")).getFirst();
            var rich = service.enrich(event("group"), policy, new AiChatbotWikiService.WikiRichMessage("[[chat-image:" + candidate.get("token") + "]]", List.of(), 0), List.of(result));
            assertEquals(1, rich.attachments().size()); assertTrue(rich.content().contains("CC BY-SA"));
            assertTrue(rich.attachments().getFirst().url().startsWith("base64://"));
            settings.save(new AiChatbotMediaSettings(false, "", "", "ALL", 48, 3, false, "commons", ""));
            assertThrows(IllegalArgumentException.class, () -> service.candidates(context, "red", true));
        }
    }
    private PluginEvent event(String group) { return new PluginEvent("1", "message_receive", "milky", "qq", group, "", null, null, Map.of(), "message_receive", Map.of(), "connection", "bot", "msg"); }
}
