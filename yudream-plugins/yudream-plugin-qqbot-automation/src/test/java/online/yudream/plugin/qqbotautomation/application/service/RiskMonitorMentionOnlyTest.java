package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse;
import online.yudream.base.plugin.spi.system.ai.PluginAiService;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingService;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 风险监测是群消息触发的 AI 调用；旧配置没有 aiMentionOnly 时同样只送检 @ 机器人的消息。 */
class RiskMonitorMentionOnlyTest {
    private final RiskMonitorServiceTest.InMemoryDocuments documents = new RiskMonitorServiceTest.InMemoryDocuments();
    private final AutomationPolicyService policies = new AutomationPolicyService(documents);
    private final List<String> prompts = new ArrayList<>();

    @Test void storedPolicyWithoutTheFieldNeverSendsUnmentionedChatToAi() {
        store(Map.of());
        try (var monitor = monitor()) {
            for (int i = 0; i < 12; i++) monitor.handle(event("普通发言" + i, List.of()));
            for (int i = 0; i < 12; i++) monitor.handle(event("找别人" + i, List.of("other")));
            monitor.flush(System.currentTimeMillis() + 120_000);
            assertEquals(0, prompts.size());
        }
    }

    @Test void mentionedMessagesAreStillInspectedOnce() {
        store(Map.of());
        try (var monitor = monitor()) {
            monitor.handle(event("未提及", List.of()));
            for (int i = 0; i < 5; i++) monitor.handle(event("提及机器人" + i, List.of("bot")));
            assertEquals(1, prompts.size());
            assertTrue(prompts.getFirst().contains("提及机器人4"));
            assertFalse(prompts.getFirst().contains("未提及"));
        }
    }

    @Test void turningTheSwitchOnDropsChatAlreadyBuffered() {
        store(Map.of("aiMentionOnly", false));
        try (var monitor = monitor()) {
            for (int i = 0; i < 3; i++) monitor.handle(event("缓冲" + i, List.of()));
            store(Map.of("aiMentionOnly", true));
            monitor.flush(System.currentTimeMillis() + 120_000);
            assertEquals(0, prompts.size());
        }
    }

    @Test void groupOverrideInheritsOrReplacesTheDefaultAndSurvivesSaving() {
        store(Map.of());
        assertTrue(policies.resolve("connection", "group").aiMentionOnly());
        var defaults = policies.resolve("connection", "another");
        var saved = policies.saveDefaults(new online.yudream.plugin.qqbotautomation.application.dto.AutomationPolicy("connection", "", true, false, "", false,
                List.of(), List.of(), false, true, "", "", true, 5, 60, false, false, List.of(), false, 50, 600, 90, 86400, "",
                false, null, null, false, false));
        assertTrue(defaults.aiMentionOnly());
        assertFalse(saved.aiMentionOnly());
        assertFalse(policies.resolve("connection", "group").aiMentionOnly());
        var inherit = new online.yudream.plugin.qqbotautomation.application.dto.AutomationPolicyOverride("connection", "group",
                null, null, null, null, null, null, null, null, null, null);
        assertNull(inherit.aiMentionOnly());
    }

    private void store(Map<String, Object> extra) {
        var document = new HashMap<String, Object>(Map.of("connectionId", "connection", "enabled", true, "riskMonitorEnabled", true, "riskBatchSize", 5));
        document.putAll(extra);
        documents.save("automation-policy-default", "connection", document);
    }
    private RiskMonitorService monitor() {
        PluginAiService ai = proxy(PluginAiService.class, (method, args) -> {
            prompts.add(((PluginAiChatRequest) args[0]).userPrompt());
            return CompletableFuture.completedFuture(new PluginAiChatResponse("[]", List.of()));
        });
        FrameworkServices framework = proxy(FrameworkServices.class, (method, args) -> switch (method) {
            case "ai" -> ai;
            case "users" -> proxy(PluginUserService.class, (name, values) -> Optional.empty());
            case "messaging" -> proxy(PluginMessagingService.class, (name, values) -> List.of());
            default -> throw new AssertionError(method);
        });
        return new RiskMonitorService(policies, documents, framework, new GroupModerationService(framework));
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
