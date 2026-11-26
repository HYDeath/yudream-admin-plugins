package online.yudream.plugin.qqbotautomation.infrastructure.media;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;

class CommentCardTest {
    @Test void escapesPlatformTextAndBoundsLongUnicodeContentAndRows() {
        var post = new MediaResolver.Post("<img src=x onerror=alert(1)>", List.of(), "", new MediaResolver.CommentSource("bilibili", "123"));
        var comments = IntStream.range(0, 15).mapToObj(i -> new MediaResolver.Comment("</strong><script>x</script>", "😀".repeat(300) + "<iframe>", -1)).toList();
        String html = CommentCard.html(post, comments);
        assertTrue(html.contains("B 站 · 评论区")); assertTrue(html.contains("选取 10 条"));
        assertFalse(html.contains("<img")); assertFalse(html.contains("<script")); assertFalse(html.contains("<iframe"));
        assertTrue(html.contains("&lt;img")); assertTrue(html.contains("😀".repeat(180) + "…"));
        assertEquals(10, html.split("<article>", -1).length - 1);
        assertFalse(html.contains("赞 -1"));
        assertFalse(html.contains("\uFFFD"));
    }
}
