package online.yudream.base.plugin.questionbank.application;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import online.yudream.base.plugin.questionbank.domain.Question;
import online.yudream.base.plugin.questionbank.domain.QuestionType;
import online.yudream.base.plugin.questionbank.infrastructure.FakeDocumentStore;
import online.yudream.base.plugin.questionbank.infrastructure.QuestionRepository;
import online.yudream.base.plugin.questionbank.infrastructure.QuizScoreRepository;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse;
import online.yudream.base.plugin.spi.system.ai.PluginAiService;
import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageResult;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 简答题 AI 判分只接受 @ 机器人的作答；客观题本地判分，未 @ 的数字等直接作答照常处理。 */
class QqQuizMentionOnlyTest {
    private final FakeDocumentStore documents = new FakeDocumentStore();
    private final SettingsService settings = new SettingsService(documents);
    private final List<String> sent = new ArrayList<>();
    private int aiCalls;

    @Test void shortAnswersReachAiOnlyWhenTheBotIsMentioned() {
        try (var quiz = start(QuestionType.SHORT)) {
            assertTrue(sent.getFirst().contains("@"), "出题提示要说明需要 @ 机器人");
            int before = sent.size();
            quiz.onMessage(event("随便聊聊", List.of()), context());
            quiz.onMessage(event("482913", List.of()), context());
            quiz.onMessage(event("问别人", List.of("member")), context());
            quiz.onMessage(event("问全体", List.of("all")), context());
            assertEquals(0, aiCalls);
            assertEquals(before, sent.size(), "未 @ 的闲聊不应被当成作答回复");
            quiz.onMessage(event("我的作答", List.of("bot")), context());
            assertEquals(1, aiCalls);
        }
    }

    @Test void unmentionedPlainNumberStillReachesLocalGrading() {
        try (var quiz = start(QuestionType.FILL)) {
            quiz.onMessage(event("42", List.of()), context());
            assertEquals(0, aiCalls);
            assertTrue(sent.getLast().contains("抢答成功"));
        }
    }

    @Test void switchDefaultsToOnForOldSettingsAndCanBeTurnedOff() {
        documents.save("qb_settings", "global", Map.of("qqAiGrading", true));
        assertTrue(settings.qqAiMentionOnly());
        assertEquals(true, settings.settingsView().get("qqAiMentionOnly"));
        settings.updateQqAiMentionOnly(null);
        assertTrue(settings.qqAiMentionOnly());
        settings.updateQqAiMentionOnly(false);
        assertFalse(settings.qqAiMentionOnly());
        assertTrue(settings.qqAiGrading());
        try (var quiz = start(QuestionType.SHORT)) {
            quiz.onMessage(event("我的作答", List.of()), context());
            assertEquals(1, aiCalls);
        }
    }

    private QqQuizService start(QuestionType type) {
        var questions = new QuestionRepository(documents);
        questions.save(new Question("q", type, null, List.of(), "题干", List.of(), null, List.of(), List.of(List.of("42")),
                "参考", null, 3, Question.STATUS_ENABLED, "1", "管理员", 1L, 1L));
        var quiz = new QqQuizService(questions, settings, new QuizScoreService(new QuizScoreRepository(documents), framework()), framework());
        quiz.startQuiz(new PluginCommandContext(event("/抽题", List.of()), "抽题", List.of(), null), context());
        return quiz;
    }
    private PluginContext context() {
        return proxy(PluginContext.class, (method, args) -> {
            if (method.equals("framework")) return framework();
            throw new AssertionError(method);
        });
    }
    private FrameworkServices framework() {
        PluginAiService ai = proxy(PluginAiService.class, (method, args) -> {
            aiCalls++;
            return CompletableFuture.completedFuture(new PluginAiChatResponse("WRONG", List.of()));
        });
        PluginMessagingService messaging = proxy(PluginMessagingService.class, (method, args) -> {
            sent.add(String.valueOf(((PluginMessageRequest) args[0]).content().content()));
            return CompletableFuture.completedFuture(new PluginMessageResult(List.of("id"), false, false));
        });
        return proxy(FrameworkServices.class, (method, args) -> switch (method) {
            case "ai" -> ai;
            case "messaging" -> messaging;
            default -> throw new UnsupportedOperationException(method);
        });
    }
    private static PluginEvent event(String content, List<String> mentions) {
        return new PluginEvent("seq", "message_receive", "milky", "player", "group", content, null, null,
                Map.of("mentions", mentions), "message_receive", Map.of(), "connection", "bot", content);
    }
    private interface Call { Object invoke(String method, Object[] args); }
    private static <T> T proxy(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> call.invoke(method.getName(), args)));
    }
}
