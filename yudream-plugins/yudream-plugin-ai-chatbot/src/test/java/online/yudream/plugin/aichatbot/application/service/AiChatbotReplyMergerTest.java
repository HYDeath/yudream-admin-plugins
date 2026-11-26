package online.yudream.plugin.aichatbot.application.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AiChatbotReplyMergerTest {
    @Test
    void mergesTwoShortBubblesIntoOne() {
        assertEquals(List.of("会啊，只是不在同一时区起床😏我又不用赶早八，服务器在线我就醒着"),
                AiChatbotReplyMerger.merge(List.of("会啊，只是不在同一时区起床😏", "我又不用赶早八，服务器在线我就醒着")));
    }

    @Test
    void joinsContinuationWithoutPunctuationWithSpaceBetweenLatinWords() {
        assertEquals(List.of("I was thinking about it"), AiChatbotReplyMerger.merge(List.of("I was", "thinking about it")));
    }

    @Test
    void keepsStandaloneStickerAndQuoteSeparate() {
        assertEquals(List.of("先说结论，重启就能好", "[[chat-image:sticker:1]]"),
                AiChatbotReplyMerger.merge(List.of("先说结论，重启就能好", "[[chat-image:sticker:1]]")));
        assertEquals(List.of("[CQ:reply,id=42]看这里", "两分钟后再说"),
                AiChatbotReplyMerger.merge(List.of("[CQ:reply,id=42]看这里", "两分钟后再说")));
    }

    @Test
    void keepsMultilineParagraphIntact() {
        assertEquals(List.of("第一句", "第二句\n第二行"),
                AiChatbotReplyMerger.merge(List.of("第一句", "第二句\n第二行")));
    }

    @Test
    void keepsLongParagraphsApart() {
        String first = "这是一段比较长的话，".repeat(12);
        String second = "这是另一段同样很长的话，".repeat(12);
        assertEquals(2, AiChatbotReplyMerger.merge(List.of(first, second)).size());
    }
}
