package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingConnection;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingRawService;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.qqbotautomation.application.dto.AutomationPolicy;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JoinVerificationServiceTest {

    /** 官网核对的一次申请：依次返回 verdicts，最后一个重复；failures 为审批接口先失败几次。 */
    private final class WebsiteJoin {
        final InMemoryDocuments documents = new InMemoryDocuments();
        final java.util.List<Map<String, Object>> sent = new java.util.ArrayList<>();
        final java.util.List<Long> waits = new java.util.ArrayList<>();
        final java.util.Deque<WebsiteAdmissionService.Verdict> verdicts = new java.util.ArrayDeque<>();
        int failures = 0;
        int lookups = 0;

        WebsiteJoin(WebsiteAdmissionService.Verdict... results) { verdicts.addAll(List.of(results)); }

        void handle(String comment, Map<String, Object> nativeData) {
            AutomationPolicyService policies = new AutomationPolicyService(documents);
            policies.saveDefaults(new AutomationPolicy("website-bot", "", true, false, "", true,
                    List.of("allow"), List.of(), true, true, "", ""));
            Map<String, Object> saved = documents.findById("automation-policy-default", "website-bot").orElseThrow();
            saved.put("websiteApprovalRequired", true);
            documents.save("automation-policy-default", "website-bot", saved);
            FrameworkServices base = framework("website-bot", true, new AtomicReference<>(), new AtomicReference<>(), "ALLOW", documents);
            PluginMessagingRawService raw = (PluginMessagingRawService) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{PluginMessagingRawService.class}, (proxy, invoked, args) -> {
                        assertEquals("set_group_add_request", args[1]);
                        sent.add(new HashMap<>((Map<String, Object>) args[2]));
                        return failures-- > 0 ? CompletableFuture.failedFuture(new IllegalStateException("http 500"))
                                : CompletableFuture.completedFuture(Map.of());
                    });
            FrameworkServices framework = (FrameworkServices) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{FrameworkServices.class}, (proxy, invoked, args) -> switch (invoked.getName()) {
                        case "messagingRaw" -> raw;
                        case "ai" -> throw new AssertionError("官网核对不使用 AI");
                        default -> invoked.invoke(base, args);
                    });
            var service = new JoinVerificationService(policies, framework, new GroupModerationService(framework), event -> {
                lookups++;
                return verdicts.size() > 1 ? verdicts.poll() : verdicts.peek();
            });
            service.delay = (task, millis) -> { waits.add(millis); task.run(); };
            service.handle(new PluginEvent("", "group_request", "milky", "member", "review-group", comment, null, null,
                    Map.of("requestId", "jr-9"), "GROUP_JOIN_REQUEST", nativeData, "website-bot", "self", "jr-9"));
        }

        Map<String, Object> audit() {
            return documents.findById("join-verification-audit", "website-bot:review-group:jr-9").orElse(null);
        }
    }

    private static WebsiteAdmissionService.Verdict verdict(WebsiteAdmissionService.Outcome outcome, String reason) {
        return new WebsiteAdmissionService.Verdict(outcome, reason);
    }
    private static final WebsiteAdmissionService.Verdict DOWN = verdict(WebsiteAdmissionService.Outcome.UNAVAILABLE, "");

    @Test
    void websiteDecisionIsSentWithItsReasonAndIgnoresAnswersAndAi() {
        var approved = new WebsiteJoin(verdict(WebsiteAdmissionService.Outcome.APPROVE, ""));
        approved.handle("604827", Map.of());
        assertEquals("approve", approved.sent.getFirst().get("op"));
        var rejected = new WebsiteJoin(verdict(WebsiteAdmissionService.Outcome.REJECT, "请先在官网通过审核"));
        rejected.handle("allow", Map.of());
        assertEquals("decline", rejected.sent.getFirst().get("op"), "命中关键词也不放行");
        assertEquals("请先在官网通过审核", rejected.sent.getFirst().get("reject_reason"));
        assertEquals("jr-9", rejected.sent.getFirst().get("join_request_id"));
    }

    @Test
    void unconfiguredGroupIsLeftToItsAdmins() {
        var ignored = new WebsiteJoin(verdict(WebsiteAdmissionService.Outcome.IGNORED, ""));
        ignored.handle("allow", Map.of());
        assertTrue(ignored.sent.isEmpty());
        assertEquals(null, ignored.audit());
    }

    @Test
    void logTellsUnrecognisedApplicantFromUnconfiguredGroup() {
        String unconfigured = logOf(new WebsiteJoin(verdict(WebsiteAdmissionService.Outcome.IGNORED, "")));
        assertTrue(unconfigured.contains("该群没有在 QQ 机器人里启用"), unconfigured);

        var approveOnly = new WebsiteJoin(verdict(WebsiteAdmissionService.Outcome.IGNORED, "验证码不对或已失效"));
        String unrecognised = logOf(approveOnly);
        assertTrue(approveOnly.sent.isEmpty(), "仍然留给群管理员，不发审批");
        assertEquals(null, approveOnly.audit());
        assertTrue(unrecognised.contains("官网没有认出或不能放行申请人"), unrecognised);
        assertTrue(unrecognised.contains("验证码不对或已失效"), unrecognised);
        assertTrue(!unrecognised.contains("没有在 QQ 机器人里启用"), unrecognised);
    }

    private static String logOf(WebsiteJoin join) {
        var logger = java.util.logging.Logger.getLogger(JoinVerificationService.class.getName());
        var lines = new StringBuilder();
        var handler = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord row) { lines.append(row.getMessage()).append('\n'); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(handler);
        try {
            join.handle("你好", Map.of());
        } finally {
            logger.removeHandler(handler);
        }
        return lines.toString();
    }

    @Test
    void shortOutageIsRetriedThenDecided() {
        var join = new WebsiteJoin(DOWN, DOWN, verdict(WebsiteAdmissionService.Outcome.APPROVE, ""));
        join.handle("604827", Map.of());
        assertEquals(List.of(2_000L, 5_000L), join.waits);
        assertEquals("approve", join.sent.getFirst().get("op"));
        assertEquals(1, join.sent.size());
    }

    @Test
    void longOutageIsRejectedNeverApproved() {
        var join = new WebsiteJoin(DOWN);
        join.handle("604827", Map.of());
        assertEquals(6, join.lookups);
        assertEquals("decline", join.sent.getFirst().get("op"));
        assertEquals(JoinVerificationService.UNAVAILABLE_REASON, join.sent.getFirst().get("reject_reason"));
    }

    @Test
    void failedSendIsRetriedAndFinallyRecorded() {
        var recovered = new WebsiteJoin(verdict(WebsiteAdmissionService.Outcome.APPROVE, ""));
        recovered.failures = 1;
        recovered.handle("604827", Map.of());
        assertEquals(2, recovered.sent.size());
        assertEquals("SENT", recovered.audit().get("status"));
        var broken = new WebsiteJoin(verdict(WebsiteAdmissionService.Outcome.APPROVE, ""));
        broken.failures = 99;
        broken.handle("604827", Map.of());
        assertEquals(3, broken.sent.size());
        assertEquals("FAILED", broken.audit().get("status"));
    }

    @Test
    void requestAlreadyApprovedByQqIsOnlyRecorded() {
        var join = new WebsiteJoin(verdict(WebsiteAdmissionService.Outcome.REJECT, "x"));
        join.handle("hi", Map.of("native", Map.of("auto_approved", Map.of("strategy_id", "s1"))));
        assertTrue(join.sent.isEmpty());
        assertEquals("AUTO_APPROVED", join.audit().get("status"));
    }

    @Test
    void codesAreMaskedInAudit() {
        var join = new WebsiteJoin(verdict(WebsiteAdmissionService.Outcome.APPROVE, ""));
        join.handle("问题：验证码？：6048", Map.of());
        assertEquals("问题:验证码?:******", join.audit().get("comment"));
        assertEquals("****** / ****** / 123", JoinVerificationService.masked("６０４８ / 60 48 / 123"));
    }

    @Test
    void approvesUsingMilkyGroupRequestEndpointAndTheNativePayload() {
        Invocation invocation = invoke("allow", "101");

        assertEquals("accept_group_request", invocation.method());
        assertEquals(101L, invocation.payload().get("notification_seq"));
        assertEquals("join_request", invocation.payload().get("notification_type"));
        assertEquals(777L, invocation.payload().get("group_id"));
        assertEquals(false, invocation.payload().get("is_filtered"));
        assertEquals("APPROVE", invocation.audit().get("decision"));
    }

    @Test
    void rejectsUsingMilkyGroupRequestEndpointAndTheNativePayload() {
        Invocation invocation = invoke("deny", "102");

        assertEquals("reject_group_request", invocation.method());
        assertEquals(102L, invocation.payload().get("notification_seq"));
        assertEquals("join_request", invocation.payload().get("notification_type"));
        assertEquals("REJECT", invocation.audit().get("decision"));
    }

    @Test
    void approvesOfficialJoinUsingJoinRequestIdAndVerifyInfo() {
        Invocation invocation = invokeOfficial(null, "jr-42", Map.of(
                "group_id", "g-open",
                "user_id", "member-open",
                "join_request_id", "jr-42",
                "verify_info", Map.of("method", "verify_message", "verify_message", "allow")), null);

        assertEquals("set_group_add_request", invocation.method());
        assertEquals("g-open", invocation.payload().get("group_id"));
        assertEquals("member-open", invocation.payload().get("user_id"));
        assertEquals(Boolean.TRUE, invocation.payload().get("approve"));
        assertEquals("approve", invocation.payload().get("op"));
        assertEquals("jr-42", invocation.payload().get("join_request_id"));
        assertEquals("APPROVE", invocation.audit().get("decision"));
    }

    @Test
    void officialAiFallbackApprovesUnmatchedVerifyMessage() {
        Invocation invocation = invokeOfficial(null, "jr-ai", Map.of(
                "group_id", "g-open",
                "user_id", "member-open",
                "join_request_id", "jr-ai",
                "comment", "我想进群玩"), "ALLOW");

        assertEquals("set_group_add_request", invocation.method());
        assertEquals("approve", invocation.payload().get("op"));
        assertEquals("jr-ai", invocation.payload().get("join_request_id"));
        assertEquals("APPROVE", invocation.audit().get("decision"));
    }

    @Test
    void approvesOfficialQaAnswerWhenCommentIncludesQuestion() {
        Invocation invocation = invokeOfficial("物品聚合器的作用：垃圾桶", "jr-qa", Map.of(
                "group_id", "g-open",
                "user_id", "member-open",
                "join_request_id", "jr-qa",
                "comment", "物品聚合器的作用：垃圾桶"), null);

        assertEquals("set_group_add_request", invocation.method());
        assertEquals("approve", invocation.payload().get("op"));
        assertEquals("APPROVE", invocation.audit().get("decision"));
    }

    @Test
    void skipsOfficialRobotAddEventWithoutSendingApproval() {
        InMemoryDocuments documents = new InMemoryDocuments();
        AutomationPolicyService policies = new AutomationPolicyService(documents);
        policies.saveDefaults(new AutomationPolicy("connection-official", "", true, false, "", true,
                List.of("allow"), List.of("deny"), false, true, "", ""));
        AtomicReference<String> method = new AtomicReference<>();
        FrameworkServices framework = framework("connection-official", true, method, new AtomicReference<>(), null, documents);
        new JoinVerificationService(policies, framework, new GroupModerationService(framework))
                .handle(new PluginEvent("", "group_request", "milky", "bot-open", "g-open",
                        "", null, null, Map.of("requestId", "g-open"), "group_request",
                        Map.of("native_type", "GROUP_ADD_ROBOT", "group_id", "g-open", "user_id", "bot-open", "request_id", "g-open"),
                        "connection-official", "self-a", "g-open"));
        assertTrue(method.get() == null, "机器人入群事件不应走审批接口");
    }

    @Test void sameRequestIdInDifferentGroupsDoesNotSuppressApproval() {
        var docs = new InMemoryDocuments(); var policies = new AutomationPolicyService(docs);
        policies.saveDefaults(new AutomationPolicy("connection-official", "", true, false, "", true, List.of("allow"), List.of(), false, true, "", ""));
        var method = new AtomicReference<String>(); var payload = new AtomicReference<Map<String,Object>>();
        var framework = framework("connection-official", true, method, payload, null, docs);
        try (var verifier = new JoinVerificationService(policies, framework)) {
            for (String group : List.of("group-a", "group-b")) verifier.handle(new PluginEvent("", "group_request", "milky", "openid", group, "allow", null, null,
                    Map.of("requestId", "same-id"), "GROUP_JOIN_REQUEST", Map.of("join_request_id", "same-id"), "connection-official", "bot", "same-id"));
            assertEquals("group-b", payload.get().get("group_id"));
            assertTrue(docs.findById("join-verification-audit", "connection-official:group-a:same-id").isPresent());
            assertTrue(docs.findById("join-verification-audit", "connection-official:group-b:same-id").isPresent());
        }
    }
    @Test void closeCancelsAiAndNeverSubmitsALateApproval() {
        var docs = new InMemoryDocuments(); var policies = new AutomationPolicyService(docs);
        policies.saveDefaults(new AutomationPolicy("connection-official", "", true, false, "", true, List.of(), List.of(), true, true, "", ""));
        var method = new AtomicReference<String>(); var ai = new CompletableFuture<online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse>();
        var delegate = framework("connection-official", true, method, new AtomicReference<>(), null, docs);
        var framework = (FrameworkServices) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{FrameworkServices.class}, (p,m,args) -> {
            if (m.getName().equals("ai")) return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{online.yudream.base.plugin.spi.system.ai.PluginAiService.class}, (a,b,c) -> ai);
            return m.invoke(delegate,args);
        });
        var verifier = new JoinVerificationService(policies, framework);
        verifier.handle(new PluginEvent("", "group_request", "milky", "openid", "group", "我想进群", null, null, Map.of("requestId", "pending"),
                "GROUP_JOIN_REQUEST", Map.of("join_request_id", "pending"), "connection-official", "bot", "pending"));
        verifier.close(); assertTrue(ai.isCancelled());
        ai.complete(new online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse("ALLOW", List.of()));
        assertTrue(method.get() == null);
    }
    @Test void failOpenActuallyApprovesButExplicitAiRejectionIsNeverApproved() {
        for (String answer : List.of("REJECT", "unrecognized", "ALLOW")) {
            var f = new ModerationTestSupport();
            f.documents.save("automation-policy-default", "connection-a", Map.of("joinVerificationEnabled", true, "aiFallbackEnabled", true, "failClosed", false));
            f.ai = CompletableFuture.completedFuture(new online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse(answer, List.of()));
            try (var verifier = new JoinVerificationService(f.policies, f.framework)) {
                verifier.handle(new PluginEvent("", "group_request", "milky", "member-open", "777", "unknown", null, null,
                        Map.of("requestId", "jr"), "GROUP_JOIN_REQUEST", Map.of("join_request_id", "jr"), "connection-a", "bot", "jr"));
            }
            assertEquals("REJECT".equals(answer) ? "decline" : "approve", f.invocations.getFirst().payload().get("op"));
        }
    }

    @Test void milkyNormalizesStringSequenceAndCarriesFilteredInvitationTypeFromNestedPayload() {
        var f = new ModerationTestSupport(); f.official = false;
        f.documents.save("automation-policy-default", "connection-a", Map.of("joinVerificationEnabled", true, "approvedAnswers", List.of("allow")));
        try (var verifier = new JoinVerificationService(f.policies, f.framework)) {
            verifier.handle(new PluginEvent("", "group_request", "milky", "12345", "777", "allow", null, null,
                    Map.of("requestId", "wrapper"), "group_invited_join_request",
                    Map.of("native", Map.of("notification_seq", "9007199254740993", "is_filtered", true)), "connection-a", "bot", "m"));
        }
        var payload = f.invocations.getFirst().payload();
        assertEquals(9007199254740993L, payload.get("notification_seq"));
        assertEquals(777L, payload.get("group_id"));
        assertEquals("invited_join_request", payload.get("notification_type"));
        assertEquals(true, payload.get("is_filtered"));
    }

    private Invocation invoke(String answer, String requestId) {
        return invokeEvent("connection-a", "777", "user-a", answer, requestId,
                Map.of("notification_seq", Long.parseLong(requestId), "group_id", 777L, "initiator_id", "user-a", "comment", answer),
                false, null);
    }

    private Invocation invokeOfficial(String content, String requestId, Map<String, Object> nativeData, String aiReply) {
        return invokeEvent("connection-official", "g-open", "member-open", content, requestId, nativeData, true, aiReply);
    }

    private Invocation invokeEvent(String connectionId, String channelId, String userId, String content, String requestId,
                                   Map<String, Object> nativeData, boolean official, String aiReply) {
        InMemoryDocuments documents = new InMemoryDocuments();
        AutomationPolicyService policies = new AutomationPolicyService(documents);
        policies.saveDefaults(new AutomationPolicy(connectionId, "", true, false, "", true,
                List.of("allow", "垃圾桶"), List.of("deny"), aiReply != null, true, "", ""));
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<Map<String, Object>> payload = new AtomicReference<>();
        FrameworkServices framework = framework(connectionId, official, method, payload, aiReply, documents);

        Map<String, Object> referrer = new HashMap<>();
        if (requestId != null) {
            referrer.put("requestId", requestId);
        }
        new JoinVerificationService(policies, framework, new GroupModerationService(framework))
                .handle(new PluginEvent("", "group_request", "milky", userId, channelId,
                        content, null, null, referrer, official ? "GROUP_JOIN_REQUEST" : "group_join_request",
                        nativeData, connectionId, "self-a", requestId));

        assertTrue(method.get() != null, "应发出入群审批请求");
        return new Invocation(method.get(), payload.get(), documents.findById("join-verification-audit", connectionId + ":" + channelId + ":" + requestId).orElseThrow());
    }

    private FrameworkServices framework(String connectionId, boolean official, AtomicReference<String> method,
                                        AtomicReference<Map<String, Object>> payload, String aiReply,
                                        InMemoryDocuments documents) {
        PluginMessagingRawService raw = (PluginMessagingRawService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PluginMessagingRawService.class}, (proxy, invoked, args) -> {
                    method.set(String.valueOf(args[1]));
                    Map<String, Object> copy = new HashMap<>();
                    ((Map<?, ?>) args[2]).forEach((key, value) -> copy.put(String.valueOf(key), value));
                    payload.set(copy);
                    return CompletableFuture.completedFuture(Map.of());
                });
        Object messaging = Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{classForName("online.yudream.base.plugin.spi.system.messaging.PluginMessagingService")},
                (proxy, invoked, args) -> {
                    if ("connections".equals(invoked.getName())) {
                        return List.of(new PluginMessagingConnection(connectionId, "Bot", official ? "official" : "milky",
                                "self-a", official ? "official" : "milky"));
                    }
                    return null;
                });
        Object ai = Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{classForName("online.yudream.base.plugin.spi.system.ai.PluginAiService")},
                (proxy, invoked, args) -> {
                    if ("chat".equals(invoked.getName())) {
                        return CompletableFuture.completedFuture(
                                new online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse(aiReply, List.of()));
                    }
                    return null;
                });
        return (FrameworkServices) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{FrameworkServices.class}, (proxy, invoked, args) -> {
                    if ("messagingRaw".equals(invoked.getName())) {
                        return raw;
                    }
                    if ("messaging".equals(invoked.getName())) {
                        return messaging;
                    }
                    if ("documents".equals(invoked.getName())) {
                        return documents;
                    }
                    if ("ai".equals(invoked.getName())) {
                        return ai;
                    }
                    return null;
                });
    }

    private Class<?> classForName(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Invocation(String method, Map<String, Object> payload, Map<String, Object> audit) { }

    private static final class InMemoryDocuments implements PluginDocumentStore {
        private final Map<String, Map<String, Object>> values = new HashMap<>();

        @Override public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            Map<String, Object> copy = new HashMap<>(document);
            values.put(collection + ":" + id, copy);
            return copy;
        }
        @Override public Optional<Map<String, Object>> findById(String collection, String id) {
            return Optional.ofNullable(values.get(collection + ":" + id)).map(HashMap::new);
        }
        @Override public List<Map<String, Object>> findAll(String collection, int page, int size) { return List.of(); }
        @Override public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) { return List.of(); }
        @Override public long count(String collection) { return 0; }
        @Override public void delete(String collection, String id) { values.remove(collection + ":" + id); }
    }
}
