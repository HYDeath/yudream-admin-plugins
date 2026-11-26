package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.PluginAiAgentOption;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse;
import online.yudream.base.plugin.spi.system.ai.PluginAiExecutionContext;
import online.yudream.base.plugin.spi.system.ai.PluginAiProviderOption;
import online.yudream.base.plugin.spi.system.ai.PluginAiService;
import online.yudream.base.plugin.spi.system.ai.PluginAiToolDescriptor;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotGroupPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AiChatbotAgentServiceTest {
    @Test void persistentFallbackPreservesGuestToolScopeAndCancelsTheCurrentHostRun() {
        var policy = ChatbotTestSupport.policy(Map.of("chatModels", Map.of("providerCode", "p", "modelCode", "primary",
                "fallbackModels", List.of(Map.of("providerCode", "backup", "modelCode", "secondary")))));
        var context = new PluginAiExecutionContext(null, "qq", "connection", "group", "m", "MENTION", "trace",
                List.of(), List.of("wiki.list_spaces", "wiki.search"));
        var pending = new CompletableFuture<PluginAiChatResponse>();
        var requests = new ArrayList<PluginAiChatRequest>();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            assertEquals("startAgent", method);
            var selected = (PluginAiChatRequest) args[1]; requests.add(selected);
            return new online.yudream.base.plugin.spi.system.ai.PluginAiRunHandle(selected.modelCode(),
                    selected.modelCode().equals("primary") ? CompletableFuture.failedFuture(new IllegalStateException("down")) : pending);
        });
        var ids = new ArrayList<String>();
        try (var router = new AiChatbotModelFallback()) {
            var result = new AiChatbotAgentService(ai, router).run(policy,
                    new PluginAiChatRequest("s", "q", null, null, List.of(), context, true), ids::add).toCompletableFuture();
            assertEquals(List.of("primary", "secondary"), ids);
            assertEquals(2, requests.size());
            requests.forEach(selected -> assertEquals(context, selected.executionContext()));
            result.cancel(true);
            assertEquals(true, pending.isCancelled());
        }
    }

    @org.junit.jupiter.api.Test
    void persistentRunIsLinkedBeforeCompletionAndCancellationPropagates() {
        var pending = new CompletableFuture<PluginAiChatResponse>();
        var ai = new RecordingAiService() {
            @Override public online.yudream.base.plugin.spi.system.ai.PluginAiRunHandle startAgent(String code, PluginAiChatRequest request) {
                return new online.yudream.base.plugin.spi.system.ai.PluginAiRunHandle("run-before-result", pending);
            }
        };
        var ids = new java.util.ArrayList<String>();
        var request = new PluginAiChatRequest("system", "query", null, null, List.of(), null, true);
        var run = new AiChatbotAgentService(ai).run(ChatbotTestSupport.policy(java.util.Map.of()), request, ids::add).toCompletableFuture();
        assertEquals(List.of("run-before-result"), ids);
        assertEquals(false, run.isDone());
        run.cancel(true);
        assertEquals(true, pending.isCancelled());
    }

    @Test void boundRepliesKeepTheSelectedAgentAndGuestRepliesKeepDirectChatDuringFallback() {
        var policy = ChatbotTestSupport.policy(Map.of("agentCode", "custom-agent", "chatModels", Map.of("providerCode", "p", "modelCode", "primary",
                "fallbackModels", List.of(Map.of("providerCode", "backup", "modelCode", "secondary")))));
        var calls = new ArrayList<String>();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            var request = (PluginAiChatRequest) args[args.length - 1];
            calls.add(method + ":" + request.modelCode());
            if (method.equals("runAgent")) assertEquals(policy.agentCode(), args[0]);
            return request.modelCode().equals("primary") ? CompletableFuture.failedFuture(new IllegalStateException("down"))
                    : CompletableFuture.completedFuture(new PluginAiChatResponse("ok", List.of()));
        });
        var service = new AiChatbotAgentService(ai);
        service.run(policy, new PluginAiChatRequest("s", "q", null, null, List.of(), null, true)).toCompletableFuture().join();
        var guest = new online.yudream.base.plugin.spi.system.ai.PluginAiExecutionContext(null, "qq", "connection", "group", "message", "QUESTION", "trace", List.of(), List.of("safe"));
        service.run(policy, new PluginAiChatRequest("s", "q", null, null, List.of(), guest, true)).toCompletableFuture().join();
        assertEquals(List.of("runAgent:primary", "runAgent:secondary", "chat:primary", "chat:secondary"), calls);
    }

    @Test
    void runsSelectedAgentInsteadOfDirectModelChat() {
        RecordingAiService ai = new RecordingAiService();
        AiChatbotAgentService service = new AiChatbotAgentService(ai);
        PluginAiChatRequest request = new PluginAiChatRequest("runtime", "hello", null, null, List.of(), null, true);

        PluginAiChatResponse response = service.run(AiChatbotGroupPolicy.defaults("milky", "10001"), request)
                .toCompletableFuture().join();

        assertEquals(AiChatbotGroupPolicy.BUILTIN_AGENT_CODE, ai.agentCode);
        assertEquals("agent reply", response.content());
        assertEquals(0, ai.directChatCalls);
    }

    @Test void automaticParticipationAndGuestsUseTheBuiltinGraphWithTheOriginalRestrictedContext() {
        RecordingAiService ai = new RecordingAiService();
        AiChatbotAgentService service = new AiChatbotAgentService(ai);
        for (var context : List.of(
                new PluginAiExecutionContext(1L, "qq", "connection", "group", "message", "CHAT", "trace", List.of(), List.of()),
                new PluginAiExecutionContext(1L, "qq", "connection", "group", "message", "RANDOM", "trace", List.of(), List.of()),
                new PluginAiExecutionContext(null, "qq", "connection", "group", "message", "MENTION", "trace", List.of(), List.of()))) {
            var request = new PluginAiChatRequest("runtime", "hello", null, null, List.of(), context, false);
            assertEquals("agent reply", service.run(AiChatbotGroupPolicy.defaults("connection", "group"), request).toCompletableFuture().join().content());
            assertEquals(request, ai.lastRequest);
        }
        assertEquals(0, ai.directChatCalls);
        assertEquals(AiChatbotGroupPolicy.BUILTIN_AGENT_CODE, ai.agentCode);
    }

    @Test void guestsStillCannotRunCustomWorkflowNodes() {
        var ai = new RecordingAiService();
        var context = new PluginAiExecutionContext(null, "qq", "connection", "group", "m", "MENTION", "trace", List.of(), List.of("wiki.search"));
        var request = new PluginAiChatRequest("runtime", "hello", null, null, List.of(), context, true);
        var policy = ChatbotTestSupport.policy(java.util.Map.of("agentCode", "custom-agent"));
        assertEquals("chat reply", new AiChatbotAgentService(ai).run(policy, request).toCompletableFuture().join().content());
        assertEquals(1, ai.directChatCalls);
        assertEquals(null, ai.agentCode);
    }

    private static class RecordingAiService implements PluginAiService {
        private String agentCode;
        private PluginAiChatRequest lastRequest;
        private int directChatCalls;

        @Override
        public CompletionStage<PluginAiChatResponse> chat(PluginAiChatRequest request) {
            directChatCalls++;
            return CompletableFuture.completedFuture(new PluginAiChatResponse("chat reply", List.of()));
        }

        @Override public List<PluginAiToolDescriptor> tools() { return List.of(); }
        @Override public List<PluginAiProviderOption> providers() { return List.of(); }
        @Override public List<PluginAiAgentOption> agents() { return List.of(); }

        @Override
        public CompletionStage<PluginAiChatResponse> runAgent(String agentCode, PluginAiChatRequest request) {
            this.agentCode = agentCode;
            this.lastRequest = request;
            return CompletableFuture.completedFuture(new PluginAiChatResponse("agent reply", List.of()));
        }
    }
}
