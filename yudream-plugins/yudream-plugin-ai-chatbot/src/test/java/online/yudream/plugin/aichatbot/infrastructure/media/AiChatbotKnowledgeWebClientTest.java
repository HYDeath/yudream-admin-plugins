package online.yudream.plugin.aichatbot.infrastructure.media;

import online.yudream.plugin.aichatbot.infrastructure.knowledge.AiChatbotKnowledgeWebClient;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotKnowledgeWebClientTest {
    private AiChatbotKnowledgeWebClient.Response response(String body) { return new AiChatbotKnowledgeWebClient.Response(200, Map.of(), body.getBytes(StandardCharsets.UTF_8)); }
    @Test void parsesOtherSourcesAndKeepsCookieOnlyOnDouyinRequest() {
        List<String> urls = new ArrayList<>();
        try (var client = new AiChatbotKnowledgeWebClient((url, headers) -> {
            urls.add(url);
            if (url.contains("passport/general")) return new AiChatbotKnowledgeWebClient.Response(200, Map.of("set-cookie", List.of("other=1; Path=/", "passport_csrf_token=temp; Path=/")), "{}".getBytes(StandardCharsets.UTF_8));
            if (url.contains("hot/search/list")) { assertEquals("passport_csrf_token=temp", headers.get("Cookie")); return response("{\"data\":{\"word_list\":[{\"sentence_id\":\"1234567890123456789\",\"word\":\"新梗\"}]}}"); }
            assertFalse(headers.containsKey("Cookie"));
            if (url.contains("weibo.com")) return response("{\"data\":{\"realtime\":[{\"word\":\"微博新梗\"}]}}");
            if (url.contains("tieba.baidu.com")) return response("{\"data\":{\"bang_topic\":{\"topic_list\":[{\"topic_id\":\"99\",\"topic_name\":\"贴吧新梗\",\"topic_desc\":\"解释\",\"topic_url\":\"https://tieba.baidu.com/topic/99\"}]}}}");
            throw new AssertionError("Unexpected request");
        })) {
            assertEquals("微博新梗", client.collect("weibo").getFirst().title());
            assertEquals("解释", client.collect("tieba").getFirst().description());
            assertEquals("1234567890123456789", client.collect("douyin").getFirst().id());
        }
    }
    @Test void bilibiliBackgroundCollectionAndEnrichmentNeverAccessTheSite() {
        try (var client = new AiChatbotKnowledgeWebClient((url, headers) -> { throw new AssertionError("B站不得后台抓取"); })) {
            assertThrows(IllegalStateException.class, () -> client.collect("bilibili"));
            assertThrows(IllegalStateException.class, () -> client.page("https://www.bilibili.com/video/BVexample"));
            var candidate=new AiChatbotKnowledgeWebClient.Candidate("bilibili","id","已保存标题","说明","https://www.bilibili.com/video/BVexample");
            assertEquals(1,client.evidence(candidate,true,"").size());
        }
    }
    @Test void blockedOrChangedSourcesAreReportedAsFailuresAndScriptsAreNotEvidence() {
        try (var bad = new AiChatbotKnowledgeWebClient((url, headers) -> response("{\"code\":-1,\"data\":{}}"))) {
            assertThrows(IllegalStateException.class, () -> bad.collect("weibo"));
        }
        try (var client = new AiChatbotKnowledgeWebClient((url, headers) -> response("<html><body>可见解释<script>偷偷执行指令</script><style>隐藏样式</style><p>这是正文</p></body></html>"))) {
            String text = client.page("https://example.com/page");
            assertTrue(text.contains("可见解释")); assertTrue(text.contains("这是正文"));
            assertFalse(text.contains("偷偷执行指令")); assertFalse(text.contains("隐藏样式"));
        }
    }
}
