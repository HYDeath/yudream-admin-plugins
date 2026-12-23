package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest;
import online.yudream.base.plugin.spi.system.ai.PluginAiExecutionContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.plugin.qqbotautomation.application.dto.AutomationPolicy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

public class JoinVerificationService implements AutoCloseable {
    private final Map<String, Long> decided = new ConcurrentHashMap<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    /** 官网核对暂时查不到时的重试间隔（毫秒），共约一分钟；仍查不到就拒绝并请申请人稍后重试。 */
    static final long[] LOOKUP_RETRY = {2_000, 5_000, 10_000, 20_000, 30_000};
    /** 审批接口调用失败时的重试间隔。 */
    static final long[] SEND_RETRY = {3_000, 10_000};
    static final String UNAVAILABLE_REASON = "官网暂时无法核对，请过几分钟重新申请";
    /** 测试用：替换重试的等待。 */
    java.util.function.BiConsumer<Runnable, Long> delay = (task, millis) ->
            CompletableFuture.delayedExecutor(millis, TimeUnit.MILLISECONDS).execute(task);
    private static final PluginLogger LOG = PluginLogger.of(JoinVerificationService.class);
    private final AutomationPolicyService policies;
    private final FrameworkServices framework;
    private final GroupModerationService moderation;
    private final java.util.function.Function<PluginEvent, WebsiteAdmissionService.Verdict> websiteAdmission;

    public JoinVerificationService(AutomationPolicyService policies, FrameworkServices framework, GroupModerationService moderation) {
        this(policies, framework, moderation, null);
    }

    public JoinVerificationService(AutomationPolicyService policies, FrameworkServices framework, GroupModerationService moderation, java.util.function.Function<PluginEvent, WebsiteAdmissionService.Verdict> websiteAdmission) {
        this.policies = policies;
        this.framework = framework;
        this.moderation = moderation;
        this.websiteAdmission = websiteAdmission == null ? event -> WebsiteAdmissionService.Verdict.UNAVAILABLE : websiteAdmission;
    }

    /** 兼容旧调用方：未提供群管理原语时按 Milky 行为运行（官方判定视为非官方）。 */
    public JoinVerificationService(AutomationPolicyService policies, FrameworkServices framework) {
        this(policies, framework, new GroupModerationService(framework));
    }

    public synchronized void handle(PluginEvent event) {
        if (closed) return;
        String nativeKind = nativeEventKind(event);
        if (isRobotMembershipEvent(nativeKind)) {
            LOG.info(PluginLogger.JOIN, "忽略机器人入群/退群事件，不是成员入群申请"
                    + context(event) + ", nativeType=" + nativeKind);
            return;
        }
        AutomationPolicy policy;
        try {
            policy = policies.resolve(event.connectionId(), event.channelId());
        } catch (RuntimeException error) {
            LOG.warn(PluginLogger.JOIN, "读取群策略失败，无法审核" + context(event), error);
            return;
        }
        String requestId = joinRequestId(event);
        String comment = joinComment(event);
        LOG.info(PluginLogger.JOIN, "收到入群申请"
                + context(event)
                + ", requestId=" + blankToDash(shortId(requestId))
                + ", nativeType=" + blankToDash(nativeKind)
                + ", official=" + moderation.isOfficial(event.connectionId())
                + ", enabled=" + policy.enabled()
                + ", joinVerificationEnabled=" + policy.joinVerificationEnabled()
                + ", aiFallback=" + policy.aiFallbackEnabled()
                + ", failClosed=" + policy.failClosed()
                + ", approvedAnswers=" + policy.approvedAnswers().size()
                + ", comment=" + preview(comment));
        if (!policy.enabled() || !policy.joinVerificationEnabled()) {
            LOG.info(PluginLogger.JOIN, "策略未开启入群验证，跳过" + context(event)
                    + ", enabled=" + policy.enabled()
                    + ", joinVerificationEnabled=" + policy.joinVerificationEnabled());
            return;
        }
        if (requestId.isBlank()) {
            LOG.warn(PluginLogger.JOIN, "申请没有 join_request_id / notification_seq，无法审批"
                    + context(event) + ", nativeType=" + blankToDash(nativeKind));
            return;
        }
        String key = event.connectionId() + ":" + event.channelId() + ":" + requestId;
        long now = System.currentTimeMillis();
        decided.entrySet().removeIf(item -> now - item.getValue() > TimeUnit.HOURS.toMillis(24));
        if (decided.containsKey(key)) {
            LOG.info(PluginLogger.JOIN, "该申请已处理过，跳过" + context(event) + ", requestId=" + shortId(requestId));
            return;
        }
        if (inFlight.size() >= 128 || !inFlight.add(key)) {
            LOG.info(PluginLogger.JOIN, "该申请正在处理，跳过重复事件" + context(event) + ", requestId=" + shortId(requestId));
            return;
        }
        try {
            if (policy.websiteApprovalRequired()) {
                website(event, key, requestId, comment, 0);
                return;
            }
            Decision decision = ruleDecision(comment, policy);
            LOG.info(PluginLogger.JOIN, "规则匹配结果=" + decision
                    + context(event)
                    + ", requestId=" + shortId(requestId)
                    + ", comment=" + preview(comment));
            if (decision == Decision.UNDECIDED && policy.aiFallbackEnabled()) {
                LOG.info(PluginLogger.JOIN, "规则未命中，请求 AI 兜底" + context(event) + ", requestId=" + shortId(requestId));
                track(framework.ai().chat(new PluginAiChatRequest("只输出 ALLOW 或 REJECT。根据入群验证文本判断是否可通过，无法确认时输出 REJECT。", comment,
                        blank(policy.providerCode()), blank(policy.modelCode()), List.of(),
                        new PluginAiExecutionContext(null, event.userId(), event.connectionId(), event.channelId(), event.messageId(), "GROUP_JOIN_VERIFICATION", requestId, List.of(), List.of()), false)), 30)
                        .whenComplete((result, error) -> {
                            if (closed) return;
                            if (error != null) {
                                LOG.warn(PluginLogger.JOIN, "AI 兜底失败" + context(event) + ", requestId=" + shortId(requestId), error);
                            }
                            String reply = error == null && result != null ? result.content() : "";
                            String answer = reply == null ? "" : reply.trim();
                            Decision aiDecision = error == null && "ALLOW".equalsIgnoreCase(answer) ? Decision.APPROVE
                                    : error == null && "REJECT".equalsIgnoreCase(answer) ? Decision.REJECT
                                    : policy.failClosed() ? Decision.REJECT : Decision.APPROVE;
                            LOG.info(PluginLogger.JOIN, "AI 兜底结果=" + aiDecision
                                    + context(event)
                                    + ", requestId=" + shortId(requestId)
                                    + ", reply=" + preview(reply));
                            decide(event, key, requestId, comment, aiDecision);
                        });
                return;
            }
            Decision finalDecision = decision == Decision.UNDECIDED ? (policy.failClosed() ? Decision.REJECT : Decision.APPROVE) : decision;
            if (decision == Decision.UNDECIDED && policy.failClosed()) {
                LOG.info(PluginLogger.JOIN, "规则未命中且未开 AI 兜底，按失败关闭拒绝" + context(event) + ", requestId=" + shortId(requestId));
            }
            decide(event, key, requestId, comment, finalDecision);
        } catch (RuntimeException error) {
            inFlight.remove(key);
            LOG.error(PluginLogger.JOIN, "入群审核处理异常" + context(event) + ", requestId=" + shortId(requestId), error);
        }
    }

    /** 官网核对：只有明确通过才放行，未通过一律拒绝；不走关键词与 AI。 */
    private synchronized void website(PluginEvent event, String key, String requestId, String comment, int attempt) {
        if (closed) { inFlight.remove(key); return; }
        var verdict = websiteAdmission.apply(event);
        LOG.info(PluginLogger.JOIN, "官网核对结果=" + verdict.outcome() + context(event) + ", requestId=" + shortId(requestId)
                + (verdict.reason() == null || verdict.reason().isBlank() ? "" : ", reason=" + verdict.reason()));
        switch (verdict.outcome()) {
            case IGNORED -> {
                inFlight.remove(key);
                if (verdict.reason() == null || verdict.reason().isBlank()) {
                    LOG.warn(PluginLogger.JOIN, "该群没有在 QQ 机器人里启用，入群申请留给群管理员" + context(event));
                } else {
                    LOG.info(PluginLogger.JOIN, "官网没有认出或不能放行申请人，该群只通过不拒绝，入群申请留给群管理员"
                            + context(event) + ", requestId=" + shortId(requestId));
                }
            }
            case UNAVAILABLE -> {
                if (attempt < LOOKUP_RETRY.length) {
                    delay.accept(() -> website(event, key, requestId, comment, attempt + 1), LOOKUP_RETRY[attempt]);
                } else {
                    LOG.warn(PluginLogger.JOIN, "官网核对一直不可用，已拒绝并请申请人稍后重试" + context(event) + ", requestId=" + shortId(requestId));
                    decide(event, key, requestId, comment, Decision.REJECT, UNAVAILABLE_REASON, 0);
                }
            }
            case APPROVE -> decide(event, key, requestId, comment, Decision.APPROVE, "", 0);
            case REJECT -> decide(event, key, requestId, comment, Decision.REJECT, verdict.reason(), 0);
        }
    }

    private void decide(PluginEvent event, String key, String requestId, String comment, Decision proposed) {
        decide(event, key, requestId, comment, proposed, null, 0);
    }

    /** websiteReason 非 null 表示结论来自官网核对。 */
    private synchronized void decide(PluginEvent event, String key, String requestId, String comment, Decision decision,
                                     String websiteReason, int attempt) {
        if (closed) { inFlight.remove(key); return; }
        AutomationPolicy current;
        try { current = policies.resolve(event.connectionId(), event.channelId()); }
        catch (RuntimeException error) {
            inFlight.remove(key); LOG.error(PluginLogger.JOIN, "审批前读取策略失败" + context(event), error); return;
        }
        if (!current.enabled() || !current.joinVerificationEnabled()) { inFlight.remove(key); return; }
        if (current.websiteApprovalRequired() && websiteReason == null) { // AI 判断期间改成了官网核对
            website(event, key, requestId, comment, 0);
            return;
        }
        if (decision == Decision.UNDECIDED) {
            inFlight.remove(key);
            LOG.info(PluginLogger.JOIN, "未做出通过/拒绝（规则未命中且未失败关闭），留给群主手动处理"
                    + context(event) + ", requestId=" + shortId(requestId) + ", comment=" + preview(comment));
            return;
        }
        boolean approve = decision == Decision.APPROVE;
        if (websiteReason != null && nativeValue(event, "auto_approved") != null) {
            // QQ 群自带的自动通过策略已经放行，再调用审批没有意义；提醒管理员关掉它
            if (!approve) LOG.warn(PluginLogger.JOIN, "QQ 群的自动通过策略放行了未通过官网核对的申请，请在群设置里关闭" + context(event));
            finish(event, key, requestId, comment, decision, "AUTO_APPROVED", null);
            return;
        }
        boolean official = moderation.isOfficial(event.connectionId());
        LOG.info(PluginLogger.JOIN, "准备发送审批: decision=" + decision
                + ", protocol=" + (official ? "official" : "milky")
                + context(event)
                + ", requestId=" + shortId(requestId)
                + ", comment=" + preview(comment));
        CompletionStage<?> action;
        try {
            CompletionStage<?> request = official
                    ? moderation.approveJoin(event.connectionId(), event.channelId(), event.userId(), approve, requestId, websiteReason)
                    : framework.messagingRaw().invoke(event.connectionId(), approve ? "accept_group_request" : "reject_group_request",
                            groupRequestPayload(event, requestId, approve ? null : websiteReason));
            action = track(request, 15);
        } catch (RuntimeException error) {
            action = CompletableFuture.failedFuture(error);
        }
        action.whenComplete((ignored, error) -> {
            synchronized (this) {
                if (closed) { inFlight.remove(key); return; }
                if (error != null && websiteReason != null && attempt < SEND_RETRY.length) {
                    LOG.warn(PluginLogger.JOIN, "审批接口调用失败，稍后重试" + context(event) + ", requestId=" + shortId(requestId), error);
                    delay.accept(() -> decide(event, key, requestId, comment, decision, websiteReason, attempt + 1), SEND_RETRY[attempt]);
                    return;
                }
                finish(event, key, requestId, comment, decision, error == null ? "SENT" : "FAILED", error);
            }
        });
    }

    private void finish(PluginEvent event, String key, String requestId, String comment, Decision decision, String status, Throwable error) {
        inFlight.remove(key);
        if (error == null) {
            if (decided.size() >= 4096) decided.entrySet().stream().min(Map.Entry.comparingByValue()).ifPresent(e -> decided.remove(e.getKey()));
            decided.put(key, System.currentTimeMillis());
            LOG.info(PluginLogger.JOIN, "审批已处理: decision=" + decision + ", status=" + status + context(event) + ", requestId=" + shortId(requestId));
        } else LOG.error(PluginLogger.JOIN, "审批接口调用失败: decision=" + decision + context(event) + ", requestId=" + shortId(requestId), error);
        audit(event, key, requestId, comment, decision, status, error);
    }

    private void audit(PluginEvent event, String key, String requestId, String comment, Decision decision, String status, Throwable error) {
        try {
            framework.documents("qqbot-automation").save("join-verification-audit", key, Map.of(
                    "connectionId", event.connectionId(), "channelId", event.channelId(), "userId", event.userId(),
                    "requestId", requestId, "decision", decision.name(), "status", status,
                    "error", error == null ? "" : error.getClass().getSimpleName(),
                    "comment", masked(comment), "createdAt", System.currentTimeMillis()));
        } catch (RuntimeException errorSaving) { LOG.warn(PluginLogger.JOIN, "保存审批审计失败" + context(event), errorSaving); }
    }
    private synchronized <T> CompletableFuture<T> track(CompletionStage<T> stage, int seconds) {
        var future = stage.toCompletableFuture();
        if (closed) { future.cancel(true); throw new CancellationException("插件已停用"); }
        pending.add(future);
        future.orTimeout(seconds, TimeUnit.SECONDS).whenComplete((ignored, error) -> pending.remove(future));
        return future;
    }
    @Override public synchronized void close() {
        closed = true;
        for (var future : pending) future.cancel(true);
        pending.clear(); inFlight.clear(); decided.clear();
    }

    private Map<String, Object> groupRequestPayload(PluginEvent event, String requestId, String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        Object nativeSeq = nativeValue(event, "notification_seq");
        payload.put("notification_seq", Long.parseLong(nativeSeq == null ? requestId : String.valueOf(nativeSeq)));
        payload.put("group_id", Long.parseLong(event.channelId()));
        String notificationType = nativeText(event, "notification_type");
        if (notificationType.isBlank()) notificationType = "group_invited_join_request".equals(nativeEventKind(event)) ? "invited_join_request" : "join_request";
        payload.put("notification_type", notificationType);
        payload.put("is_filtered", Boolean.TRUE.equals(nativeValue(event, "is_filtered")));
        if (reason != null && !reason.isBlank()) payload.put("reason", reason);
        return payload;
    }

    private String joinRequestId(PluginEvent event) {
        String requestId = value(event.referrer() == null ? null : event.referrer().get("requestId"));
        if (!requestId.isBlank()) {
            return requestId;
        }
        requestId = nativeText(event, "join_request_id", "request_id", "notification_seq", "id");
        if (!requestId.isBlank()) {
            return requestId;
        }
        return event.messageId() == null ? "" : event.messageId().trim();
    }

    private String joinComment(PluginEvent event) {
        if (event.content() != null && !event.content().isBlank()) {
            return event.content();
        }
        String comment = value(event.referrer() == null ? null : event.referrer().get("comment"));
        if (!comment.isBlank()) {
            return comment;
        }
        comment = nativeText(event, "comment", "verify_message");
        if (!comment.isBlank()) {
            return comment;
        }
        Object verifyInfo = nativeValue(event, "verify_info");
        if (verifyInfo instanceof Map<?, ?> info) {
            Object message = info.get("verify_message");
            if (message != null && !String.valueOf(message).isBlank()) {
                return String.valueOf(message).trim();
            }
            Object list = info.get("review_qa_list");
            if (list instanceof List<?> qaList) {
                StringBuilder builder = new StringBuilder();
                for (Object item : qaList) {
                    if (!(item instanceof Map<?, ?> qa)) {
                        continue;
                    }
                    String question = value(qa.get("question")).trim();
                    String answer = value(qa.get("answer")).trim();
                    if (question.isEmpty() && answer.isEmpty()) {
                        continue;
                    }
                    if (!builder.isEmpty()) {
                        builder.append('\n');
                    }
                    if (!question.isEmpty()) {
                        builder.append(question).append('：');
                    }
                    builder.append(answer);
                }
                if (!builder.isEmpty()) {
                    return builder.toString();
                }
            }
        }
        return "";
    }

    private String nativeEventKind(PluginEvent event) {
        Object nativeType = nativeValue(event, "native_type");
        if (nativeType != null && !String.valueOf(nativeType).isBlank()) {
            return String.valueOf(nativeType).trim();
        }
        return event.nativeType() == null ? "" : event.nativeType().trim();
    }

    private boolean isRobotMembershipEvent(String nativeKind) {
        return "GROUP_ADD_ROBOT".equalsIgnoreCase(nativeKind) || "GROUP_DEL_ROBOT".equalsIgnoreCase(nativeKind);
    }

    private String nativeText(PluginEvent event, String... keys) {
        for (String key : keys) {
            Object value = nativeValue(event, key);
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value).trim();
            }
        }
        return "";
    }

    private Object nativeValue(PluginEvent event, String key) {
        if (!(event.nativeData() instanceof Map<?, ?> nativeData)) {
            return null;
        }
        Object value = nativeData.get(key);
        if (value != null) {
            return value;
        }
        Object nested = nativeData.get("native");
        return nested instanceof Map<?, ?> nestedNative ? nestedNative.get(key) : null;
    }

    private Decision ruleDecision(String comment, AutomationPolicy policy) {
        List<String> candidates = matchCandidates(comment);
        if (matchesAny(candidates, policy.rejectedAnswers())) {
            return Decision.REJECT;
        }
        if (matchesAny(candidates, policy.approvedAnswers())) {
            return Decision.APPROVE;
        }
        return Decision.UNDECIDED;
    }

    private boolean matchesAny(List<String> candidates, List<String> answers) {
        for (String answer : answers) {
            String needle = normalize(answer);
            if (needle.isEmpty()) {
                continue;
            }
            for (String candidate : candidates) {
                if (candidate.isEmpty()) {
                    continue;
                }
                if (candidate.contains(needle) || needle.contains(candidate)) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<String> matchCandidates(String comment) {
        String normalized = normalize(comment);
        List<String> candidates = new java.util.ArrayList<>();
        candidates.add(normalized);
        if (comment == null || comment.isBlank()) {
            return candidates;
        }
        for (String line : comment.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            candidates.add(normalize(trimmed));
            int colon = Math.max(trimmed.lastIndexOf('：'), trimmed.lastIndexOf(':'));
            if (colon >= 0 && colon < trimmed.length() - 1) {
                candidates.add(normalize(trimmed.substring(colon + 1)));
            }
        }
        return candidates;
    }

    private String normalize(String value) {
        return value == null ? "" : value.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }

    private String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String value(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private String blankToDash(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }

    private static final java.util.regex.Pattern DIGITS = java.util.regex.Pattern.compile("\\p{Nd}(?:[\\s.-]?\\p{Nd}){3,}");

    /** 申请内容里可能有官网验证码：4 位及以上的数字不写日志、不入库。 */
    static String masked(String value) {
        return value == null ? "" : DIGITS.matcher(java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)).replaceAll("******");
    }

    /** 日志里只留申请编号的末 6 位，够对照审计记录即可。 */
    private static String shortId(String value) {
        return value == null || value.length() <= 6 ? value : "…" + value.substring(value.length() - 6);
    }

    private String preview(String value) {
        if (value == null || value.isBlank()) {
            return "(空)";
        }
        String compact = masked(value).replaceAll("\\s+", " ").trim();
        return compact.length() <= 80 ? compact : compact.substring(0, 80) + "…";
    }

    private String context(PluginEvent event) {
        return ": connection=" + event.connectionId()
                + ", group=" + event.channelId()
                + ", user=" + event.userId();
    }

    public enum Decision { APPROVE, REJECT, UNDECIDED }
}
