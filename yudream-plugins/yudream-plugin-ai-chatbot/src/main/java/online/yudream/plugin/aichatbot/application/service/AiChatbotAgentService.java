package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse;
import online.yudream.base.plugin.spi.system.ai.PluginAiService;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotGroupPolicy;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

public class AiChatbotAgentService {
    private final PluginAiService ai;
    private final AiChatbotModelFallback models;
    private final AiChatbotImageCompletion images;

    public AiChatbotAgentService(PluginAiService ai) {
        this(ai, new AiChatbotModelFallback());
    }

    public AiChatbotAgentService(PluginAiService ai, AiChatbotModelFallback models) {
        this(ai, models, null);
    }

    public AiChatbotAgentService(PluginAiService ai, AiChatbotModelFallback models, AiChatbotImageCompletion images) {
        this.ai = Objects.requireNonNull(ai, "ai");
        this.models = Objects.requireNonNull(models, "models");
        this.images = images;
    }

    public CompletionStage<PluginAiChatResponse> run(AiChatbotGroupPolicy policy, PluginAiChatRequest request) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(request, "request");
        // 内置编排在宿主的本轮工具白名单内运行；自定义图仅用于已绑定成员明确 @。
        boolean direct = direct(policy, request);
        return models.run(scope(policy, direct), policy.chatModels(), request,
                selected -> direct ? ai.chat(selected) : ai.runAgent(policy.agentCode(), selected));
    }

    /** 日志分析只调用无工具聊天，不运行群聊 Agent 或读取群历史。 */
    CompletionStage<PluginAiChatResponse> analyzeMinecraftLogs(AiChatbotGroupPolicy policy, PluginAiChatRequest request) {
        return models.run("chat:" + policy.connectionId() + ":" + policy.channelId() + ":minecraft-logs",
                policy.chatModels(), request, ai::chat);
    }

    /** 尽早关联宿主持久运行；取消本轮 future 时同步取消宿主任务，不让超时模型继续空跑。 */
    public CompletionStage<PluginAiChatResponse> run(AiChatbotGroupPolicy policy, PluginAiChatRequest request, Consumer<String> started) {
        return models.run(scope(policy, direct(policy, request)), policy.chatModels(), request,
                selected -> start(policy, selected, started));
    }

    private CompletionStage<PluginAiChatResponse> start(AiChatbotGroupPolicy policy, PluginAiChatRequest request, Consumer<String> started) {
        online.yudream.base.plugin.spi.system.ai.PluginAiRunHandle handle;
        try {
            boolean direct = !AiChatbotGroupPolicy.BUILTIN_AGENT_CODE.equals(policy.agentCode()) && request.executionContext() != null
                    && (request.executionContext().userId() == null || !"MENTION".equals(request.executionContext().trigger()));
            handle = direct ? ai.startChat(request) : ai.startAgent(policy.agentCode(), request);
        } catch (UnsupportedOperationException unsupported) {
            return direct(policy, request) ? ai.chat(request) : ai.runAgent(policy.agentCode(), request);
        }
        started.accept(handle.runId() == null ? "" : handle.runId());
        if (images != null && AiChatbotGroupPolicy.BUILTIN_AGENT_CODE.equals(policy.agentCode())
                && request.toolCallingEnabled() && request.executionContext() != null
                && "MENTION".equals(request.executionContext().trigger())
                && request.executionContext().allowsTool("image.generate")
                && handle.runId() != null && !handle.runId().isBlank())
            return images.observe(handle, request.executionContext());
        var completion = new CompletableFuture<PluginAiChatResponse>();
        handle.result().whenComplete((phase, error) -> {
            if (error != null) completion.completeExceptionally(error);
            else if (phase != null && "WAITING".equals(phase.status())) completion.completeExceptionally(
                    new online.yudream.base.plugin.spi.system.ai.PluginAiInteractionRequiredException(handle.runId()));
            else completion.complete(phase);
        });
        completion.whenComplete((result, error) -> { if (completion.isCancelled()) handle.result().toCompletableFuture().cancel(true); });
        return completion;
    }

    private boolean direct(AiChatbotGroupPolicy policy, PluginAiChatRequest request) {
        return !AiChatbotGroupPolicy.BUILTIN_AGENT_CODE.equals(policy.agentCode()) && request.executionContext() != null
                && (request.executionContext().userId() == null || !"MENTION".equals(request.executionContext().trigger()));
    }

    private String scope(AiChatbotGroupPolicy policy, boolean direct) {
        return "chat:" + policy.connectionId() + ":" + policy.channelId() + ":" + (direct ? "direct" : policy.agentCode());
    }

    AiChatbotParticipationService participation() { return new AiChatbotParticipationService(ai); }
}
