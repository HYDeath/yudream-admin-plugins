package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotGroupPolicy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.*;

class AiChatbotParticipationFallbackTest {
    private static final PluginAiExecutionContext EXECUTION = new PluginAiExecutionContext(123L, "qq", "connection", "group",
            "m", "CHAT", "trace", List.of("*"), List.of("*"));
    private static final AiChatbotChatContext.Snapshot SNAPSHOT = new AiChatbotChatContext.Snapshot(
            List.of(new PluginAiChatMessage("assistant", "刚才说过的观点")),
            "{\"messageId\":\"m\",\"speakerRole\":\"user\",\"content\":\"Minecraft新话题\"}");

    private static AiChatbotGroupPolicy policy(boolean fallback, boolean explicitChat) {
        var conversation = new java.util.LinkedHashMap<String, Object>();
        conversation.put("mode", "NATURAL");
        conversation.put("participation", Map.of("providerUsage", "decision", "providerCode", "jev", "modelCode", "jev-latest",
                "fallbackToChatOnFailure", fallback, "probabilityMin", 0.1, "probabilityMax", 0.1));
        if (explicitChat) { conversation.put("providerCode", "group-chat"); conversation.put("modelCode", "body-model"); }
        return ChatbotTestSupport.policy(Map.of("persona", "喜欢Minecraft", "conversation", conversation));
    }

    private static PluginAiDecisionResponse participation(boolean interested) {
        var response = AiChatbotParticipationServiceTest.response("JOIN", interested, false, "NEUTRAL", "none");
        return new PluginAiDecisionResponse(response.answers(), "actual-chat", "actual-model", 23L, 7L, "fallback-run");
    }

    private static final class Fixture {
        final List<PluginAiDecisionRequest> requests = new ArrayList<>();
        final List<String> stages = new ArrayList<>();
        Throwable primaryFailure = new IllegalStateException("Jev 判断请求失败（HTTP 502，已尝试 2 次）：上游服务暂不可用");
        Throwable fallbackFailure;
        PluginAiDecisionResponse answer = participation(true);
        CompletionStage<PluginAiDecisionResponse> primaryPending;
        boolean synchronousFailure;
        final PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            assertEquals("decide", method, "回退必须继续通过宿主 typed decision");
            var request = (PluginAiDecisionRequest) args[0]; requests.add(request);
            if (requests.size() == 1) {
                if (primaryPending != null) return primaryPending;
                if (synchronousFailure) throw (RuntimeException) primaryFailure;
                return CompletableFuture.failedFuture(primaryFailure);
            }
            return fallbackFailure == null ? CompletableFuture.completedFuture(answer) : CompletableFuture.failedFuture(fallbackFailure);
        });
        final AiChatbotParticipationService service = new AiChatbotParticipationService(ai, () -> 0.5);
        final AiChatbotParticipationService.Diagnostics diagnostics = (code, description, data) -> stages.add(code);
        AiChatbotParticipationService.Participation assess(AiChatbotGroupPolicy policy) {
            return service.assess("scope", policy, SNAPSHOT, EXECUTION, List.of("m"), diagnostics).toCompletableFuture().join();
        }
    }

    @Test void temporaryJevFailuresUseOneRestrictedChatJudgementWithTheSameStateAndQuestions() {
        for (int status : List.of(451, 502, 503, 504)) {
            var f = new Fixture();
            f.primaryFailure = new CompletionException(new IllegalStateException("Jev 判断请求失败（HTTP " + status + "，已尝试 2 次）：上游服务暂不可用"));
            var result = f.assess(policy(true, true));
            assertTrue(result.reply()); assertEquals(1, result.probability());
            assertEquals(2, f.requests.size());
            var primary = f.requests.getFirst(); var fallback = f.requests.getLast();
            assertEquals("decision", primary.providerUsage()); assertEquals("chat", fallback.providerUsage());
            assertEquals("group-chat", fallback.providerCode()); assertEquals("body-model", fallback.modelCode());
            assertSame(primary.state(), fallback.state()); assertEquals(primary.questions(), fallback.questions());
            assertNull(fallback.executionContext().userId());
            assertTrue(fallback.executionContext().permissions().isEmpty()); assertTrue(fallback.executionContext().allowedToolNames().isEmpty());
            assertEquals(EXECUTION.traceId(), fallback.executionContext().traceId());
            assertEquals("CHAT_PARTICIPATION_FALLBACK", fallback.executionContext().trigger());
            assertEquals("group", fallback.executionContext().channelId());
            assertEquals(true, result.facts().get("fallback")); assertEquals("jev", result.facts().get("primaryProvider"));
            assertTrue(result.facts().get("fallbackReason").toString().contains(String.valueOf(status)));
            assertEquals("actual-chat", result.facts().get("provider")); assertEquals("actual-model", result.facts().get("model"));
            assertEquals("fallback-run", result.facts().get("runId")); assertEquals(23L, result.facts().get("inputTokens"));
            assertEquals(List.of("decision_fallback_start", "decision_fallback_success", "model_decision", "opportunity", "sampling"), f.stages);
        }
    }

    @Test void fallbackFollowsSystemChatDefaultWhenGroupHasNoExplicitReplyModelAndStillHonorsProbability() {
        var f = new Fixture(); f.answer = participation(false);
        var result = f.assess(policy(true, false));
        assertFalse(result.reply(), "回退只恢复判断，不强制回复");
        assertEquals("PROBABILITY_MISS", result.reason()); assertEquals(0.1, result.probability(), 1e-9);
        assertNull(f.requests.getLast().providerCode()); assertNull(f.requests.getLast().modelCode());
    }

    @Test void disabledFallbackAndNonTemporaryFailuresNeverSwitchProvider() {
        var disabled = new Fixture();
        assertThrows(CompletionException.class, () -> disabled.assess(policy(false, true)));
        assertEquals(1, disabled.requests.size()); assertTrue(disabled.stages.isEmpty());
        for (String message : List.of("Jev 判断请求失败（HTTP 401）", "Jev 判断请求失败（HTTP 402）",
                "Jev 判断请求失败（HTTP 422）", "Jev 判断请求失败（HTTP 429）", "Jev 判断请求失败（HTTP 500）",
                "判断端点不存在或未启用：jev", "今日 AI token 额度已用完", "判断模型不存在：jev-latest",
                "判断响应的问题集合不匹配", "Jev 判断调用失败：HttpTimeoutException", "chat provider HTTP 502",
                "Jev 判断请求失败（HTTP 502）：上游 HTTP 401：上游认证失败",
                "Jev 判断请求失败（HTTP 502）：上游 HTTP 402：上游余额不足",
                "Jev 判断请求失败（HTTP 502）：上游 HTTP 429：上游请求受限")) {
            var f = new Fixture(); f.primaryFailure = new IllegalStateException(message);
            assertThrows(CompletionException.class, () -> f.assess(policy(true, true)), message);
            assertEquals(1, f.requests.size(), message); assertTrue(f.stages.isEmpty(), message);
        }
    }

    @Test void wrappedRegionRestrictionIsKeptInTheFallbackReason() {
        var f = new Fixture();
        f.primaryFailure = new IllegalStateException("Jev 判断请求失败（HTTP 502）：上游 HTTP 451：服务不支持当前地区，请联系端点服务商确认可用区域");
        var result = f.assess(policy(true, true));
        assertTrue(result.reply()); assertEquals(2, f.requests.size());
        assertEquals("Jev HTTP 502，上游 HTTP 451：服务不支持当前地区", result.facts().get("fallbackReason"));
    }

    @Test void chatPrimaryNeverRecursivelyFallsBackEvenIfAnErrorMentionsJev() {
        var f = new Fixture();
        var policy = ChatbotTestSupport.policy(Map.of("conversation", Map.of("participation", Map.of("providerCode", "cheap", "modelCode", "judge"))));
        assertThrows(CompletionException.class, () -> f.assess(policy));
        assertEquals(1, f.requests.size());
    }

    @Test void failedChatFallbackPropagatesItsErrorAndRecordsBothAttemptsWithoutLooping() {
        var f = new Fixture(); f.fallbackFailure = new IllegalStateException("聊天模型暂不可用");
        var error = assertThrows(CompletionException.class, () -> f.assess(policy(true, true)));
        assertEquals("聊天模型暂不可用", error.getCause().getMessage());
        assertEquals(2, f.requests.size()); assertEquals(List.of("decision_fallback_start", "decision_fallback_error"), f.stages);
    }

    @Test void draftFallbackCanRejectStaleContentAndKeepsTheFullRecentState() {
        var f = new Fixture();
        f.answer = new PluginAiDecisionResponse(Map.of("fresh", AiChatbotParticipationServiceTest.noul(0.1)), "chat", "body", 20L, 1L, "draft-run");
        var result = f.service.checkDraft(policy(true, true), SNAPSHOT, EXECUTION, "过时的草稿", f.diagnostics).toCompletableFuture().join();
        assertFalse(result.reply()); assertEquals(true, result.facts().get("fallback"));
        assertEquals(List.of("draft_check_fallback_start", "draft_check_fallback_success"), f.stages);
        var fallback = f.requests.getLast(); assertEquals("CHAT_DECISION_FALLBACK", fallback.executionContext().trigger());
        assertTrue(fallback.state().toString().contains("过时的草稿")); assertTrue(fallback.state().toString().contains("刚才说过的观点"));
        assertEquals(Map.of("fresh", f.requests.getFirst().questions().get("fresh")), fallback.questions());
    }

    @Test void synchronousProviderFailureUsesTheSameFallbackAndDiagnosticFailureDoesNotBreakIt() {
        var f = new Fixture(); f.synchronousFailure = true;
        var result = f.service.assess("scope", policy(true, true), SNAPSHOT, EXECUTION, List.of("m"),
                (code, description, data) -> { throw new IllegalStateException("记录暂不可用"); }).toCompletableFuture().join();
        assertTrue(result.reply()); assertEquals(2, f.requests.size());
    }

    @Test void stoppingPluginBeforePrimaryFailurePreventsASecondModelCall() {
        var f = new Fixture(); var pending = new CompletableFuture<PluginAiDecisionResponse>(); f.primaryPending = pending;
        var result = f.service.assess("scope", policy(true, true), SNAPSHOT, EXECUTION, List.of("m"), f.diagnostics);
        f.service.clear(); pending.completeExceptionally(f.primaryFailure);
        assertThrows(CompletionException.class, () -> result.toCompletableFuture().join());
        assertEquals(1, f.requests.size()); assertTrue(f.stages.isEmpty());
    }
}
