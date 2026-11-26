package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.PluginAiChatMessage;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotReplyDeduplicatorTest {
    private PluginAiChatMessage own(String text, long ageSeconds) throws Exception {
        return new PluginAiChatMessage("assistant", ChatbotTestSupport.JSON.writeValueAsString(Map.of(
                "content", text, "time", Instant.now().minusSeconds(ageSeconds).toString())));
    }
    @Test void removesRepeatedPlanItemsAndRecentOwnRepliesDespiteCosmeticChanges() throws Exception {
        var result = AiChatbotReplyDeduplicator.filter(List.of("今晚我们一起去看电影。", "今晚我们一起去看电影！", "我想看悬疑片", "我想看悬疑片。"),
                List.of(own("今晚我们一起去看电影", 30)), true);
        assertEquals(List.of("我想看悬疑片"), result);
        assertEquals(List.of("Hello world!"), AiChatbotReplyDeduplicator.filter(List.of("Hello world!", "Ｈｅｌｌｏ，WORLD。"), List.of(), true));
    }
    @Test void explicitMentionsCanRepeatAnAnswerButTheSamePlanStillCannotRepeatIt() throws Exception {
        assertEquals(List.of("可以检查一下服务器配置"), AiChatbotReplyDeduplicator.filter(
                List.of("可以检查一下服务器配置", "可以检查一下服务器配置！"), List.of(own("可以检查一下服务器配置", 1)), false));
    }
    @Test void oldAnswersOtherSpeakersAndShortReactionsDoNotGetPermanentlySuppressed() throws Exception {
        var history = List.of(own("今晚我们一起去看电影", 601), own("哈哈", 1),
                new PluginAiChatMessage("user", "今晚我们一起去看电影"), new PluginAiChatMessage("assistant", "旧纯文本"));
        assertEquals(List.of("今晚我们一起去看电影", "哈哈"), AiChatbotReplyDeduplicator.filter(List.of("今晚我们一起去看电影", "哈哈"), history, true));
    }
}
