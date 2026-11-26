package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.messaging.*;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotOutboundServiceTest {
    @Test void sendsEveryOfficialImageInOrderAndRetainsPassiveReplyId() {
        List<PluginMessageRequest> sent = new ArrayList<>();
        var messaging = ChatbotTestSupport.proxy(PluginMessagingService.class, (method, args) -> {
            sent.add((PluginMessageRequest) args[0]); return CompletableFuture.completedFuture(new PluginMessageResult(List.of("sent"), false, false));
        });
        var event = new PluginEvent("1", "message_receive", "milky", "qq", "g", "你好", null, null, Map.of("mentionSelf", true), "message_receive", Map.of("native_type", "GROUP_AT_MESSAGE_CREATE"), "connection", "bot", "passive-id");
        var message = new AiChatbotWikiService.WikiRichMessage("看看 [[chat-image:one]] 和 [[chat-image:two]]", List.of(
                new PluginMessageContent.Attachment("base64://one", "chat-image:one", "image/gif"),
                new PluginMessageContent.Attachment("base64://two", "chat-image:two", "image/png")), 2);
        new AiChatbotOutboundService(messaging).send(event, message, Map.of("msg_id", "passive-id")).toCompletableFuture().join();
        assertEquals(3, sent.size());
        assertEquals(0, sent.getFirst().content().attachments().size());
        assertEquals(PluginMessageContent.Type.IMAGE, sent.get(1).content().type());
        assertEquals("base64://two", sent.get(2).content().content());
        assertTrue(sent.getFirst().content().content().contains("qqbot-at-user"));
        assertFalse(sent.getFirst().content().content().contains("[["));
        assertEquals("passive-id", sent.get(1).content().referrer().get("msg_id"));
    }
    @Test void recordsEachDeliveredPartAndStopsAfterAPartialFailure() {
        var sent = new ArrayList<PluginMessageRequest>();
        var delivered = new ArrayList<AiChatbotOutboundService.Delivered>();
        var messaging = ChatbotTestSupport.proxy(PluginMessagingService.class, (method, args) -> {
            sent.add((PluginMessageRequest) args[0]);
            return sent.size() == 2 ? CompletableFuture.failedFuture(new IllegalStateException("rejected"))
                    : CompletableFuture.completedFuture(new PluginMessageResult(List.of("delivered"), false, false));
        });
        var event = new PluginEvent("1", "message_receive", "milky", "qq", "g", "", null, null, Map.of(), "message_receive", Map.of(), "connection", "bot", "id");
        var messages = List.of(new AiChatbotWikiService.WikiRichMessage("第一句", List.of(), 0),
                new AiChatbotWikiService.WikiRichMessage("第二句", List.of(), 0), new AiChatbotWikiService.WikiRichMessage("第三句", List.of(), 0));
        try (var outbound = new AiChatbotOutboundService(messaging)) {
            assertThrows(java.util.concurrent.CompletionException.class, () -> outbound.sendTurn(event, messages, Map.of(), 5, 0, () -> true, delivered::add).toCompletableFuture().join());
            assertEquals(2, sent.size()); assertEquals(1, delivered.size());
            assertEquals("第一句", delivered.getFirst().message().content());
            assertEquals(List.of("delivered"), delivered.getFirst().messageIds());
        }
    }
    @Test void pureOfficialStickerHasNoBlankTextBubbleAndConsumesOneSend() {
        var sent = new ArrayList<PluginMessageRequest>();
        var messaging = ChatbotTestSupport.proxy(PluginMessagingService.class, (method, args) -> {
            sent.add((PluginMessageRequest) args[0]); return CompletableFuture.completedFuture(new PluginMessageResult(List.of("image"), false, false));
        });
        var event = new PluginEvent("1", "message_receive", "milky", "qq", "g", "", null, null, Map.of("mentionSelf", true), "message_receive", Map.of("native_type", "GROUP_AT_MESSAGE_CREATE"), "connection", "bot", "id");
        var message = new AiChatbotWikiService.WikiRichMessage("\n[[chat-image:one]]\n", List.of(new PluginMessageContent.Attachment("base64://one", "chat-image:one", "image/gif")), 1);
        try (var outbound = new AiChatbotOutboundService(messaging)) {
            assertEquals(1, outbound.sendTurn(event, List.of(message), Map.of("msg_id", "id"), 1, 0, () -> true, ignored -> { }).toCompletableFuture().join());
            assertEquals(1, sent.size());
            assertEquals(PluginMessageContent.Type.IMAGE, sent.getFirst().content().type());
            assertEquals("base64://one", sent.getFirst().content().content());
        }
    }
    @Test void stoppingDuringPacingSuppressesRemainingMessages() throws Exception {
        var first = new CompletableFuture<Void>();
        var sent = new ArrayList<PluginMessageRequest>();
        var enabled = new java.util.concurrent.atomic.AtomicBoolean(true);
        var messaging = ChatbotTestSupport.proxy(PluginMessagingService.class, (method, args) -> {
            sent.add((PluginMessageRequest) args[0]); first.complete(null);
            return CompletableFuture.completedFuture(new PluginMessageResult(List.of("sent"), false, false));
        });
        var event = new PluginEvent("1", "message_receive", "milky", "qq", "g", "", null, null, Map.of(), "message_receive", Map.of(), "connection", "bot", "id");
        try (var outbound = new AiChatbotOutboundService(messaging)) {
            var completion = outbound.sendTurn(event, List.of(new AiChatbotWikiService.WikiRichMessage("第一句", List.of(), 0),
                    new AiChatbotWikiService.WikiRichMessage("第二句", List.of(), 0)), Map.of(), 3, 80, enabled::get, ignored -> { });
            first.get(1, java.util.concurrent.TimeUnit.SECONDS); enabled.set(false);
            assertEquals(1, completion.toCompletableFuture().get(1, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, sent.size());
        }
    }
    @Test void detectsMissingDeliveryEvidence() {
        var messaging = ChatbotTestSupport.proxy(PluginMessagingService.class, (method, args) -> CompletableFuture.completedFuture(new PluginMessageResult(List.of(""), false, false)));
        var event = new PluginEvent("1", "message_receive", "milky", "qq", "g", "", null, null, Map.of(), "message_receive", Map.of(), "connection", "bot", "id");
        assertThrows(java.util.concurrent.CompletionException.class, () -> new AiChatbotOutboundService(messaging)
                .send(event, new AiChatbotWikiService.WikiRichMessage("hi", List.of(), 0), Map.of()).toCompletableFuture().join());
    }
}
