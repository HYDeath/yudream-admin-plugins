package online.yudream.plugin.aichatbot.application.service;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotReplyPlanTest {
    @Test void supportsSeveralMessagesWithRealNewlinesAndPreservesImageTokens() {
        var plan = AiChatbotReplyPlan.parse("```json\n{\"messages\":[\"第一句\\n第二行\",\"[[chat-image:sticker:123]]\",\"第三句\"]}\n```", 2);
        assertEquals(List.of("第一句\n第二行", "[[chat-image:sticker:123]]"), plan.messages());
    }
    @Test void supportsLegacyTextAndSilentControlsWithoutLeakingPlans() {
        assertEquals(List.of("你好"), AiChatbotReplyPlan.parse("你好", 3).messages());
        for (String text : List.of("[[NO_REPLY]]", "{\"messages\":[]}", "{\"reply\":false,\"messages\":[\"不能发\"]}"))
            assertTrue(AiChatbotReplyPlan.parse(text, 3).messages().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> AiChatbotReplyPlan.parse("{\"messages\":[{\"text\":\"不支持\"}]}", 3));
        assertThrows(IllegalArgumentException.class, () -> AiChatbotReplyPlan.parse("{\"messages\":[\"截断", 3));
    }
    @Test void boundsLegacyTextToTheSamePerMessageLimitAsStructuredPlans() {
        var plan = AiChatbotReplyPlan.parse("长".repeat(6000), 3);
        assertEquals(1, plan.messages().size());
        assertEquals(4000, plan.messages().getFirst().length());
    }
    @Test void discardsSearchNarrationBeforeTheFinalPlan() throws Exception {
        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                java.util.Map.of("messages", List.of("暂未查到已核实的武器彩色命名指令。")));
        assertEquals(List.of("暂未查到已核实的武器彩色命名指令。"),
                AiChatbotReplyPlan.parse("我先查一下 wiki 里的彩色命名相关说明。" + json, 3).messages());
    }
    @Test void keepsEscapedQuotesBracesAndImagesButDropsOuterNarration() throws Exception {
        String body = "符号 {} 和 \"引号\"，路径 C:\\test [[wiki-image:1001]]";
        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("messages", List.of(body)));
        assertEquals(List.of(body), AiChatbotReplyPlan.parse("查询完成\n```json\n" + json + "\n```\n已结束", 3).messages());
    }
    @Test void onlySendsTheLastCompletePlanAndRejectsTruncatedPlansAfterNarration() {
        assertEquals(List.of("最终回复"), AiChatbotReplyPlan.parse("{\"messages\":[\"草稿\"]}检查后：{\"messages\":[\"最终回复\"]}", 3).messages());
        assertThrows(IllegalArgumentException.class, () -> AiChatbotReplyPlan.parse("我先查一下。{\"messages\":[\"未写完", 3));
        assertEquals(List.of("示例：{\"key\":1}"), AiChatbotReplyPlan.parse("示例：{\"key\":1}", 3).messages());
    }
}
