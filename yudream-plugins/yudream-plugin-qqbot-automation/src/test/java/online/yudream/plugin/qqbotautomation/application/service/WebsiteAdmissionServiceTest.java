package online.yudream.plugin.qqbotautomation.application.service;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 字段取自官方「加群申请」文档示例；数据为合成。 */
class WebsiteAdmissionServiceTest {
    static PluginEvent event(String content, Map<String, Object> nativeEvent) {
        return new PluginEvent("1797000000", "group_request", "milky", "qa-member", "qa-group", content, null, null,
                Map.of("protocol", "official", "appId", "qa-app", "requestId", "jr-1"), "GROUP_JOIN_REQUEST",
                new LinkedHashMap<>(Map.of("native", nativeEvent)), "qa-bot", "qa-self", "jr-1");
    }

    @Test
    void readsVerifyMessage() {
        assertEquals(List.of("验证码 604827"), WebsiteAdmissionService.answers(event("验证码 604827",
                Map.of("verify_info", Map.of("method", "verify_message", "verify_message", "验证码 604827")))));
    }

    @Test
    void readsAnswersButNeverTheQuestion() {
        var answers = WebsiteAdmissionService.answers(event("示例 123987 的验证码？：604827",
                Map.of("verify_info", Map.of("method", "admin_review_qa", "review_qa_list", List.of(
                        Map.of("question", "示例 123987 的验证码？", "answer", "604827"),
                        Map.of("question", "从哪知道的", "answer", "官网"))))));
        assertEquals(List.of("604827", "官网"), answers);
    }

    @Test
    void milkyCommentKeepsOnlyTheAnswer() {
        assertEquals(List.of("604827"), WebsiteAdmissionService.answers(event("问题：填 123987\n答案：604827", Map.of())));
        assertEquals(List.of("604827"), WebsiteAdmissionService.answers(event("604827", Map.of())));
        assertEquals(List.of(), WebsiteAdmissionService.answers(event("", Map.of("invited_by", "someone"))), "被邀请的申请没有填写内容");
    }

    @Test
    void missingQqrobotIsUnavailableNotApproved() {
        for (boolean declared : List.of(false, true)) {
            var context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginContext.class},
                    (self, method, args) -> {
                        if (method.getName().equals("dependencyAvailable")) return declared;
                        throw new AssertionError(method);
                    });
            assertEquals(WebsiteAdmissionService.Outcome.UNAVAILABLE, new WebsiteAdmissionService(context).apply(event("604827", Map.of())).outcome());
        }
    }
}
