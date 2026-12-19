package online.yudream.base.plugin.bilibilitriple.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CommentQueryTest {
    @Test void decodesPublicVideoLocally() {
        assertEquals("170001", CommentQuery.aid("BV17x411w7KC"));
        assertEquals("117271364113938", CommentQuery.aid("BV1pYeL6vEcT"));
        assertThrows(IllegalArgumentException.class, () -> CommentQuery.aid("BV1000000000"));
    }

    @Test void filtersOldRepliesAndReadsStringIds() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"rpid_str":"123", "member":{"mid":"42"}, "content":{"message":"test"}, "ctime":5}
                """);
        var comments = new ArrayList<BiliGateway.Comment>();
        BilibiliClient.collectComment(node, 6, comments);
        assertTrue(comments.isEmpty());
        BilibiliClient.collectComment(node, 5, comments);
        assertEquals(new BiliGateway.Comment("123", "42", "test", 5), comments.getFirst());
    }
}
