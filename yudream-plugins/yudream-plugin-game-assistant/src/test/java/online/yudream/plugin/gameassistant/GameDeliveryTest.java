package online.yudream.plugin.gameassistant;

import online.yudream.base.plugin.spi.system.messaging.*;
import online.yudream.base.plugin.spi.system.render.*;
import online.yudream.plugin.gameassistant.application.*;
import org.junit.jupiter.api.Test;
import java.awt.Color;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class GameDeliveryTest {
    static final class Messages implements PluginMessagingService {
        final List<PluginMessageRequest> replies = new CopyOnWriteArrayList<>();
        final Map<String, Integer> pushes = new ConcurrentHashMap<>();
        boolean failSecond;
        @Override public List<PluginMessagingConnection> connections() { return List.of(); }
        @Override public List<PluginMessagingGroup> groups(String connection) { return List.of(); }
        @Override public CompletionStage<PluginMessageResult> send(PluginMessageRequest request) { replies.add(request); return CompletableFuture.completedFuture(new PluginMessageResult(List.of("sent"), false, false)); }
        @Override public CompletionStage<PluginMessageResult> sendToChannel(String connection, String channel, PluginMessageContent content) {
            pushes.merge(channel, 1, Integer::sum);
            return failSecond && channel.equals("two") ? CompletableFuture.failedFuture(new IllegalStateException("transport down")) : CompletableFuture.completedFuture(new PluginMessageResult(List.of("sent"), false, false));
        }
        @Override public CompletionStage<PluginMessageResult> sendDirectToBoundUser(String user, PluginMessageContent content) { throw new AssertionError("No direct messages are needed"); }
    }
    private static PluginRenderService renderer() {
        return renderer(GameScreenshotValidatorTest.image(Color.WHITE, true));
    }
    private static PluginRenderService renderer(PluginRenderedImage image) {
        return new PluginRenderService() {
            @Override public CompletionStage<PluginRenderedImage> html(String html) { throw new UnsupportedOperationException(); }
            @Override public CompletionStage<PluginRenderedImage> markdown(String md) { throw new UnsupportedOperationException(); }
            @Override public CompletionStage<PluginRenderedImage> url(String url) { assertTrue(url.startsWith("https://www.xiaoheihe.cn/app/topic/game/pc/")); return CompletableFuture.completedFuture(image); }
        };
    }
    private static GameDeliveryService delivery(GameSettingsService settings, Messages messages) {
        return new GameDeliveryService(new SteamGameService(GameSourcesTest.steamClient(), GameSourcesTest.CLOCK), new EpicFreeGameService(uri -> GameSourcesTest.epicPayload(""), GameSourcesTest.CLOCK), settings, messages, renderer(), (name, vars, selector) -> CompletableFuture.failedFuture(new IllegalStateException("renderer down")));
    }
    @Test void epicUpdatesAreTrackedPerDestinationAndFailedDeliveryIsRetried() {
        var settings = new GameSettingsService(new TestDocuments()); var messages = new Messages();
        settings.save(new GameSettingsService.GroupSettings("connection", "one", false, true));
        settings.save(new GameSettingsService.GroupSettings("connection", "two", false, true));
        try (var service = delivery(settings, messages)) {
            messages.failSecond = true; service.tick();
            assertFalse(settings.delivered("connection", "one").isEmpty()); assertTrue(settings.delivered("connection", "two").isEmpty());
            messages.failSecond = false; service.tick(); service.tick();
            assertEquals(1, messages.pushes.get("one")); assertEquals(2, messages.pushes.get("two"));
        }
    }
    @Test void linkPreviewRequiresExplicitGroupOptInAndDeduplicatesQqShareCards() {
        var settings = new GameSettingsService(new TestDocuments()); var messages = new Messages();
        var event = new PluginEvent("seq", "message_receive", "milky", "qq", "group", "分享游戏", null, null, Map.of(), "message_receive",
                Map.of("json", "{\"jumpUrl\":\"https://www.xiaoheihe.cn/app/topic/game/pc/1245620\"}", "message_scene", "group", "msg_id", "message"), "connection", "bot", "message");
        try (var service = delivery(settings, messages)) {
            service.onMessage(event).toCompletableFuture().join(); assertTrue(messages.replies.isEmpty());
            settings.save(new GameSettingsService.GroupSettings("connection", "group", true, false));
            service.onMessage(event).toCompletableFuture().join(); service.onMessage(event).toCompletableFuture().join();
            assertEquals(2, messages.replies.size());
            assertEquals("message", messages.replies.getFirst().content().referrer().get("msg_id"));
            assertEquals("group", messages.replies.getFirst().content().referrer().get("message_scene"));
            assertEquals(PluginMessageContent.Type.IMAGE, messages.replies.getLast().content().type());
        }
    }
    @Test void disabledEpicAndPluginShutdownPreventScheduledOutboundWork() {
        var settings = new GameSettingsService(new TestDocuments()); var messages = new Messages();
        settings.save(new GameSettingsService.GroupSettings("c", "one", false, true));
        settings.save(new GameSettingsService.Settings(true, false, "CN"));
        var service = delivery(settings, messages); service.tick(); assertTrue(messages.pushes.isEmpty());
        service.close(); settings.save(new GameSettingsService.Settings(true, true, "CN")); service.tick(); assertTrue(messages.pushes.isEmpty());
    }
    @Test void emptyPushTargetsNeverFetchOrSendEpicData() {
        AtomicInteger calls = new AtomicInteger(); var settings = new GameSettingsService(new TestDocuments()); var messages = new Messages();
        var epic = new EpicFreeGameService(uri -> { calls.incrementAndGet(); throw new AssertionError(); }, GameSourcesTest.CLOCK);
        try (var service = new GameDeliveryService(new SteamGameService(GameSourcesTest.steamClient(), GameSourcesTest.CLOCK), epic, settings, messages, renderer(), (name, vars, selector) -> null)) {
            service.tick(); assertEquals(0, calls.get()); assertTrue(messages.pushes.isEmpty());
        }
    }
    @Test void screenshotFailurePreservesGameDetailsAndProvidesTheCanonicalLink() {
        var settings = new GameSettingsService(new TestDocuments()); var messages = new Messages();
        settings.save(new GameSettingsService.GroupSettings("connection", "group", true, false));
        var failedRenderer = new PluginRenderService() {
            @Override public CompletionStage<PluginRenderedImage> html(String html) { throw new UnsupportedOperationException(); }
            @Override public CompletionStage<PluginRenderedImage> markdown(String md) { throw new UnsupportedOperationException(); }
            @Override public CompletionStage<PluginRenderedImage> url(String url) { return CompletableFuture.failedFuture(new IllegalStateException("renderer down")); }
        };
        var event = new PluginEvent("preview", "message_receive", "milky", "qq", "group", "https://store.steampowered.com/app/1245620/", null, null, Map.of(), "message_receive", Map.of(), "connection", "bot", "message");
        try (var service = new GameDeliveryService(new SteamGameService(GameSourcesTest.steamClient(), GameSourcesTest.CLOCK), new EpicFreeGameService(NO_NETWORK, GameSourcesTest.CLOCK), settings, messages, failedRenderer, (name, vars, selector) -> null)) {
            service.onMessage(event).toCompletableFuture().join();
            assertEquals(2, messages.replies.size());
            assertTrue(messages.replies.getFirst().content().content().contains("艾尔登法环"));
            assertTrue(messages.replies.getFirst().content().content().contains("https://www.xiaoheihe.cn/app/topic/game/pc/1245620"));
            assertTrue(messages.replies.getLast().content().content().contains("截图暂时不可用"));
        }
    }
    @Test void blankScreenshotIsNeverSentAsASuccessfulPreview() {
        var settings = new GameSettingsService(new TestDocuments()); var messages = new Messages();
        settings.save(new GameSettingsService.GroupSettings("connection", "group", true, false));
        var event = new PluginEvent("blank-preview", "message_receive", "milky", "qq", "group", "https://store.steampowered.com/app/1245620/", null, null, Map.of(), "message_receive", Map.of(), "connection", "bot", "blank-message");
        try (var service = new GameDeliveryService(new SteamGameService(GameSourcesTest.steamClient(), GameSourcesTest.CLOCK), new EpicFreeGameService(NO_NETWORK, GameSourcesTest.CLOCK), settings, messages, renderer(GameScreenshotValidatorTest.image(Color.WHITE, false)), (name, vars, selector) -> null)) {
            assertThrows(IllegalStateException.class, () -> service.screenshot("1245620"));
            service.onMessage(event).toCompletableFuture().join();
            assertEquals(2, messages.replies.size());
            assertTrue(messages.replies.stream().allMatch(reply -> reply.content().type() == PluginMessageContent.Type.TEXT));
            assertTrue(messages.replies.getFirst().content().content().contains("https://www.xiaoheihe.cn/app/topic/game/pc/1245620"));
            assertTrue(messages.replies.getLast().content().content().contains("截图暂时不可用"));
        }
    }
    private static final online.yudream.plugin.gameassistant.infrastructure.GameJsonClient NO_NETWORK = uri -> { throw new AssertionError("Epic is unrelated to a Steam preview"); };
}
