package online.yudream.plugin.aichatbot.application.service;

import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotImageDecoder;
import org.junit.jupiter.api.Test;
import java.awt.Color;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotStickerServiceTest {
    @Test void deduplicatesBytesWithinScopeAndNeverLeaksGroupStickers() {
        var files = new ChatbotTestSupport.Files();
        var service = new AiChatbotStickerService(new ChatbotTestSupport.Documents(), files);
        var image = new AiChatbotImageDecoder().decode(ChatbotTestSupport.png(Color.BLUE), "ALL", 1);
        var shared = service.add(image, "开心", "蓝色笑脸", List.of("开心"), "1/1", "", "", "UPLOAD", true);
        var group = service.add(image, "群友开心", "开心", List.of("开心"), "1/1", "a", "g", "COLLECTED", false);
        assertEquals(group.id(), service.add(image, "重复", "", List.of(), "", "a", "g", "COLLECTED", true).id());
        assertEquals(2, files.bytes.size());
        assertEquals(List.of(shared.id()), service.search("a", "g", "开心", 5).stream().map(value -> value.id()).toList());
        service.update(group.id(), "群友开心", "开心", List.of("开心"), true);
        assertEquals(2, service.search("a", "g", "开心", 5).size());
        assertEquals(1, service.search("b", "g", "开心", 5).size());
        assertThrows(IllegalArgumentException.class, () -> service.getVisible(group.id(), "b", "g"));
        assertArrayEquals(image.bytes(), service.content(group.id()));
    }
    @Test void paginatesFilteredResultsAndDeletesOriginalFile() {
        var files = new ChatbotTestSupport.Files();
        var service = new AiChatbotStickerService(new ChatbotTestSupport.Documents(), files);
        for (int i = 0; i < 9; i++) {
            var image = new AiChatbotImageDecoder().decode(ChatbotTestSupport.png(new Color(i * 20, 0, 0)), "ALL", 1);
            service.add(image, "开心" + i, "", List.of("开心"), "", "", "", "UPLOAD", true);
        }
        var page = service.page("开心", "UPLOAD", "enabled", 2, 5);
        assertEquals(9, page.total()); assertEquals(4, page.items().size());
        service.delete(page.items().getFirst().id());
        assertEquals(8, files.bytes.size()); assertEquals(8, service.page("", "", "", 1, 10).total());
    }
    @Test void suggestsOnlyEnabledVisibleStickersAndPrioritizesTagsInsideNaturalSentences() {
        var service = new AiChatbotStickerService(new ChatbotTestSupport.Documents(), new ChatbotTestSupport.Files());
        var decoder = new AiChatbotImageDecoder();
        var happy = service.add(decoder.decode(ChatbotTestSupport.png(Color.GREEN), "ALL", 1), "庆祝", "恭喜", List.of("开心"), "", "a", "g", "UPLOAD", true);
        service.add(decoder.decode(ChatbotTestSupport.png(Color.RED), "ALL", 1), "别的群", "", List.of("开心"), "", "b", "g", "COLLECTED", true);
        service.add(decoder.decode(ChatbotTestSupport.png(Color.BLUE), "ALL", 1), "停用的", "", List.of("开心"), "", "a", "g", "UPLOAD", false);
        for (int i = 0; i < 8; i++) service.add(decoder.decode(ChatbotTestSupport.png(new Color(i * 20, 60, 80)), "ALL", 1), "其他" + i, "休息", List.of("休息"), "", "", "", "UPLOAD", true);
        var suggestions = service.suggest("a", "g", "过关啦，真的太开心了！", List.of());
        assertEquals(6, suggestions.size()); assertEquals(happy.id(), suggestions.getFirst().id());
        assertTrue(suggestions.stream().allMatch(value -> value.enabled() && !value.name().equals("别的群")));
        assertEquals(List.of(happy), service.search("a", "g", "我今天特别开心啊！", 5));
        assertFalse(service.suggest("a", "g", "开心", List.of(happy.id())).contains(happy));
    }
}
