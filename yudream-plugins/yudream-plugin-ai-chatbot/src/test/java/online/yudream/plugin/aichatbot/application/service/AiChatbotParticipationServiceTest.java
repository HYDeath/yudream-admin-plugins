package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotGroupPolicy;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotParticipationServiceTest {
    static PluginAiDecisionAnswer choice(String value) { return new PluginAiDecisionAnswer("choice", value, null, null, null, Map.of()); }
    static PluginAiDecisionAnswer noul(double value) { return new PluginAiDecisionAnswer("noul", null, null, value, null, Map.of()); }
    static PluginAiDecisionResponse response(String action, boolean interested, boolean sameTopic, String feedback, String evidence) {
        return new PluginAiDecisionResponse(Map.of("action", choice(action), "interested", noul(interested ? 1 : 0),
                "relation", choice(sameTopic ? "FOLLOW_UP" : "NEW"), "feedback", choice(feedback), "target", choice("m0"), "feedbackEvidence", choice(evidence)),
                "judge", "cheap", 10L, 2L, "run");
    }
    private static final PluginAiExecutionContext EXECUTION = new PluginAiExecutionContext(123L, "qq", "connection", "group", "m", "CHAT", "trace", List.of("*"));
    private static AiChatbotChatContext.Snapshot snapshot(String id) {
        return new AiChatbotChatContext.Snapshot(List.of(), "{\"messageId\":\"" + id + "\",\"speakerRole\":\"user\",\"content\":\"Minecraft新话题 " + id + "\"}");
    }
    private static AiChatbotGroupPolicy policy(Map<String, Object> participation) {
        return ChatbotTestSupport.policy(Map.of("persona", "喜欢Minecraft", "conversation", Map.of("mode", "NATURAL", "participation", participation)));
    }
    private static class Fixture {
        final AtomicReference<PluginAiDecisionRequest> request = new AtomicReference<>();
        PluginAiDecisionResponse answer = response("JOIN", true, false, "NEUTRAL", "none");
        final AtomicInteger draws = new AtomicInteger();
        final java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1800000000000L);
        double random = 0.5;
        final PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            assertEquals("decide", method); request.set((PluginAiDecisionRequest) args[0]); return CompletableFuture.completedFuture(answer);
        });
        final AiChatbotParticipationService service = new AiChatbotParticipationService(ai, () -> { draws.incrementAndGet(); return random; }, now::get);
        AiChatbotParticipationService.Participation assess(String scope, String id, Map<String, Object> config) {
            return service.assess(scope, policy(config), snapshot(id), EXECUTION, List.of(id)).toCompletableFuture().join();
        }
    }

    @Test void cancelledOpportunityReusesItsHitInsteadOfSpendingItOrDrawingAgain() {
        var f = new Fixture(); f.random = 0;
        f.answer = response("JOIN", false, false, "NEUTRAL", "none");
        var first = f.assess("group", "question", Map.of());
        assertTrue(first.reply()); assertEquals(2, f.draws.get());
        f.service.finished("group", first, true);
        f.answer = response("JOIN", false, true, "NEUTRAL", "none"); f.random = 0.99;
        var restored = f.assess("group", "supplement", Map.of());
        assertTrue(restored.reply()); assertEquals(first.probability(), restored.probability());
        assertEquals(true, restored.facts().get("reusedSampling")); assertEquals(2, f.draws.get());
        f.service.finished("group", first, false); // 迟到的旧回调不能关闭新尝试。
        f.service.sent("group", restored, restored.respondTo()); f.service.finished("group", restored, true);
        assertFalse(f.assess("group", "more", Map.of()).reply());
    }

    @Test void specificOpportunityExpiresEvenWhenTheGroupKeepsTalkingAndTheModelKeepsSayingFollowUp() {
        var f = new Fixture(); var first = f.assess("group", "old-question", Map.of());
        f.service.sent("group", first, first.respondTo());
        f.answer = response("JOIN", true, true, "NEUTRAL", "none");
        assertFalse(f.assess("group", "supplement", Map.of()).reply());
        f.now.addAndGet(91_000);
        var next = f.assess("group", "independent-rag-question", Map.of());
        assertTrue(next.reply()); assertEquals("WINDOW_EXPIRED", next.facts().get("opportunityBoundary"));
        assertEquals("independent-rag-question", next.facts().get("opportunityId"));
    }

    @Test void newIndependentQuestionResetsOpportunityImmediatelyAndDiagnosticsKeepTheModelAdvice() {
        var f = new Fixture(); var first = f.assess("group", "minecraft-install", Map.of());
        f.service.sent("group", first, first.respondTo());
        var next = f.assess("group", "minecraft-rules", Map.of());
        assertTrue(next.reply()); assertEquals("NEW_QUESTION_OR_TOPIC", next.facts().get("opportunityBoundary"));
        f.answer = response("JOIN", true, true, "NEUTRAL", "none");
        var blocked = f.assess("group", "follow-up", Map.of());
        assertFalse(blocked.reply()); assertEquals("JOIN", blocked.action());
        assertEquals("JOIN", blocked.facts().get("modelAction")); assertEquals("OPPORTUNITY_PENDING", blocked.reason());
        f.service.finished("group", next, false);
        assertEquals("ALREADY_CONSIDERED", f.assess("group", "again", Map.of()).reason());
    }

    @Test void expiredPendingLeaseCanRecoverAndAnOldCompletionCannotCloseTheRecovery() {
        var f = new Fixture(); var first = f.assess("group", "question", Map.of());
        f.now.addAndGet(120_001);
        var restored = f.assess("group", "question", Map.of());
        assertTrue(restored.reply()); assertEquals(true, restored.facts().get("reusedSampling"));
        f.service.finished("group", first, false);
        f.service.finished("group", restored, true);
        assertTrue(f.assess("group", "question", Map.of()).reply());
    }

    @Test void explicitPersonaInterestAlwaysParticipatesInANewOpportunityWithoutRandomDraws() {
        var f = new Fixture();
        var first = f.assess("group", "m1", Map.of());
        assertTrue(first.reply()); assertEquals(1, first.probability()); assertEquals(0, f.draws.get());
        assertEquals("INTEREST_BYPASS", first.facts().get("samplingStatus"));
        f.service.sent("group", first, first.respondTo());
        f.answer = response("JOIN", true, true, "NEUTRAL", "none");
        assertFalse(f.assess("group", "m2", Map.of()).reply(), "自己的发言不能延长同一话题参与");
        f.answer = response("JOIN", true, false, "NEUTRAL", "none");
        assertTrue(f.assess("group", "m3", Map.of()).reply(), "新话题机会应允许再次参与");
        assertEquals(0, f.draws.get());
    }

    @Test void ordinaryTopicDrawsOneProbabilityAndOneHitAndNeverRerollsTheSameOpportunity() {
        var f = new Fixture(); f.answer = response("JOIN", false, false, "NEUTRAL", "none");
        var miss = f.assess("group", "m1", Map.of("probabilityMin", 0.1, "probabilityMax", 0.3));
        assertFalse(miss.reply()); assertEquals(0.2, miss.probability(), 1e-9); assertEquals(2, f.draws.get());
        assertEquals("RANDOM_MISS", miss.facts().get("samplingStatus"));
        f.random = 0; f.answer = response("JOIN", false, true, "NEUTRAL", "none");
        assertFalse(f.assess("group", "m2", Map.of()).reply());
        assertFalse(f.assess("group", "m3", Map.of()).reply());
        assertEquals(2, f.draws.get(), "同话题不能靠逐条重抽变成必回");
        f.answer = response("JOIN", false, false, "NEUTRAL", "none");
        var hit = f.assess("group", "m4", Map.of());
        assertTrue(hit.reply()); assertEquals(4, f.draws.get());
        assertEquals("RANDOM_HIT", hit.facts().get("samplingStatus"));
    }

    @Test void continuationRequiresFreshRealEngagementAndSuccessfulRepliesBecomeAnswered() {
        var f = new Fixture(); var first = f.assess("group", "first", Map.of());
        assertFalse(f.service.answered("group", "first"), "判断通过和生成成功不等于发送成功");
        f.service.sent("group", first, first.respondTo()); assertTrue(f.service.answered("group", "first"));
        f.answer = response("CONTINUE", true, true, "NEUTRAL", "none");
        assertFalse(f.assess("group", "second", Map.of()).reply());
        f.answer = response("CONTINUE", false, true, "ENGAGED", "m0");
        var continued = f.assess("group", "second", Map.of());
        assertTrue(continued.reply()); assertEquals(1, continued.probability()); assertEquals(0, f.draws.get());
        assertEquals("ENGAGEMENT_BYPASS", continued.facts().get("samplingStatus"));
        assertFalse(f.assess("group", "second", Map.of()).reply(), "同一反馈证据只能使用一次");
        f.service.sent("group", continued, continued.respondTo());
        assertFalse(f.assess("group", "second", Map.of()).reply());
    }

    @Test void feedbackChangesTheOrdinaryTopicProbabilityOnceAndScopesStayIsolated() {
        var f = new Fixture(); var first = f.assess("group", "first", Map.of()); f.service.sent("group", first, first.respondTo());
        var fixed = Map.<String, Object>of("probabilityMin", 0.5, "probabilityMax", 0.5);
        f.answer = response("JOIN", false, false, "IGNORED", "m0");
        assertEquals(0.4, f.assess("group", "feedback", fixed).probability(), 1e-9);
        f.answer = response("LISTEN", false, true, "IGNORED", "m0"); f.assess("group", "feedback", fixed);
        f.answer = response("JOIN", false, false, "NEUTRAL", "none");
        assertEquals(0.4, f.assess("group", "next", fixed).probability(), 1e-9);
        assertEquals(0.5, f.assess("other-group", "other", fixed).probability(), 1e-9);
        f.answer = response("JOIN", true, true, "STOP", "m0");
        assertFalse(f.assess("group", "stop", Map.of()).reply(), "明确停止优先于兴趣");
    }

    @Test void cancelledContinuationResumesTheSameEngagementWithoutApplyingItsFeedbackTwice() {
        var f = new Fixture();
        var first = f.assess("group", "first", Map.of()); f.service.sent("group", first, first.respondTo());
        f.answer = response("CONTINUE", false, true, "ENGAGED", "m0");
        var continuation = f.assess("group", "feedback", Map.of());
        assertTrue(continuation.reply());
        f.service.finished("group", continuation, true);
        var resumed = f.assess("group", "feedback", Map.of());
        assertTrue(resumed.reply()); assertEquals(true, resumed.facts().get("reusedSampling"));
        assertEquals(continuation.facts().get("interactionFactor"), resumed.facts().get("interactionFactor"));
        f.service.sent("group", resumed, resumed.respondTo());
        assertFalse(f.assess("group", "feedback", Map.of()).reply());
    }

    @Test void leavingClosesTheOldOpportunityAndReleasesItsActivePointer() {
        var f = new Fixture(); var first = f.assess("group", "first", Map.of()); f.service.sent("group", first, first.respondTo());
        f.answer = response("LEAVE", false, true, "STOP", "m0");
        assertFalse(f.assess("group", "stop", Map.of()).reply());
        f.answer = response("JOIN", false, true, "NEUTRAL", "none"); f.random = 0;
        assertTrue(f.assess("group", "different-question", Map.of()).reply());
    }

    @Test void nativeDecisionSelectionUsesTypedQuestionsWithoutUserAuthorityOrTools() {
        var f = new Fixture();
        f.assess("group", "first", Map.of("providerUsage", "decision", "providerCode", "jev", "modelCode", "jev-latest"));
        var request = f.request.get();
        assertEquals("decision", request.providerUsage()); assertEquals("jev", request.providerCode());
        assertEquals(6, request.questions().size()); assertEquals("noul", request.questions().get("interested").type());
        assertEquals("choice", request.questions().get("target").type());
        assertEquals(List.of("none", "m0"), request.questions().get("target").criteria().keySet().stream().toList());
        assertFalse(request.questions().containsKey("topic"), "Jev 不生成自由文本摘要");
        assertNull(request.executionContext().userId()); assertTrue(request.executionContext().permissions().isEmpty());
        assertTrue(request.executionContext().allowedToolNames().isEmpty());
        assertTrue(request.state().toString().contains("Minecraft"));
    }

    @Test void draftCheckUsesTheIndependentModelAndFullRecentContext() {
        var received = new AtomicReference<PluginAiDecisionRequest>();
        var ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            assertEquals("decide", method); received.set((PluginAiDecisionRequest) args[0]);
            return CompletableFuture.completedFuture(new PluginAiDecisionResponse(Map.of("fresh", noul(0.1)), "cheap", "model", 10L, 2L, "run"));
        });
        var policy = ChatbotTestSupport.policy(Map.of("conversation", Map.of("providerCode", "chat", "modelCode", "body",
                "participation", Map.of("providerCode", "judge", "modelCode", "cheap"))));
        var result = new AiChatbotParticipationService(ai).checkDraft(policy,
                new AiChatbotChatContext.Snapshot(List.of(new PluginAiChatMessage("assistant", "上一条我已经说过")), "乙：已经换到电影了"),
                EXECUTION, "旧话题草稿").toCompletableFuture().join();
        assertFalse(result.reply());
        assertEquals("judge", received.get().providerCode()); assertEquals("cheap", received.get().modelCode());
        assertTrue(received.get().state().toString().contains("上一条我已经说过"));
        assertTrue(received.get().state().toString().contains("电影"));
        assertNull(received.get().executionContext().userId());
    }

    @Test void supplementalInterestsAndCurrentMessageReachTheJudgeWithoutBeingPartOfPersona() {
        var f = new Fixture();
        String message = "帮我找找ae2的mcmod地址";
        var policy = ChatbotTestSupport.policy(Map.of("persona", "你是夏萤，亲切、好奇。", "conversation", Map.of("mode", "NATURAL",
                "participation", Map.of("interests", "喜欢 Minecraft、AE2、机械动力和开发", "probabilityMin", 0d, "probabilityMax", 0d))));
        var snapshot = new AiChatbotChatContext.Snapshot(List.of(new PluginAiChatMessage("user", "之前聊的是晚饭")),
                "{\"messageId\":\"ae2-request\",\"speakerRole\":\"user\",\"content\":\"" + message + "\"}");
        var decision = f.service.assess("group", policy, snapshot, EXECUTION, List.of("ae2-request")).toCompletableFuture().join();
        var state = (Map<?, ?>) f.request.get().state();
        assertFalse(state.get("persona").toString().contains("Minecraft"));
        assertTrue(state.get("interests").toString().contains("AE2"));
        assertEquals(message, ((Map<?, ?>) state.get("newMessages")).get("m0"));
        assertEquals("ae2-request", ((Map<?, ?>) state.get("candidates")).get("m0"));
        assertTrue(decision.reply()); assertEquals(1d, decision.probability()); assertEquals(0, f.draws.get());
        f.answer = response("LISTEN", true, false, "NEUTRAL", "none");
        assertFalse(f.service.assess("group", policy, snapshot("later"), EXECUTION, List.of("later")).toCompletableFuture().join().reply(),
                "兴趣匹配不能覆盖模型判断的旁听时机");
    }

    @Test void malformedSelectionsAndUnknownEvidenceCannotCauseParticipation() {
        var f = new Fixture();
        f.answer = response("CONTINUE", true, false, "ENGAGED", "m0");
        assertFalse(f.assess("group", "first", Map.of()).reply(), "没有自己已发消息时不能把群友交流当作回应");
        var answers = new LinkedHashMap<>(f.answer.answers()); answers.put("target", choice("fabricated"));
        f.answer = new PluginAiDecisionResponse(answers, "judge", "cheap", 10L, 2L, "run");
        assertFalse(f.assess("group", "next", Map.of()).reply());
        answers.put("target", choice("m0")); answers.put("interested", noul(Double.NaN));
        f.answer = new PluginAiDecisionResponse(answers, "judge", "cheap", 10L, 2L, "run");
        assertFalse(f.assess("group", "next", Map.of()).reply());
    }

    @Test void pluginShutdownRejectsLateDecisionResults() {
        var pending = new CompletableFuture<PluginAiDecisionResponse>();
        var ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> pending);
        var service = new AiChatbotParticipationService(ai);
        var running = service.assess("group", policy(Map.of()), snapshot("first"), EXECUTION, List.of("first"));
        service.clear(); pending.complete(response("JOIN", true, false, "NEUTRAL", "none"));
        assertFalse(running.toCompletableFuture().join().reply());
    }
}
