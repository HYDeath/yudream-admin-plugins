package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.plugin.qqbotautomation.application.dto.CommunitySettings;
import online.yudream.plugin.qqbotautomation.interfaces.http.CommunityHttpFacade;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class CommunityFeaturesTest {
    @Test void onlyStructuredMentionsMatchAndConnectionsAndGroupsStaySeparate() {
        try (var f = new Fixture()) {
            f.archive.observe(event("connection-a", "777", "111", "a", "hello @222", List.of(), ""));
            f.archive.observe(event("connection-a", "777", "9007199254740993", "b", "AE2 物流", List.of("222"), ""));
            f.archive.observe(event("connection-a", "888", "111", "b", "隔壁群 AE2", List.of("222"), ""));
            f.archive.observe(event("connection-b", "777", "111", "b", "另一个连接 AE2", List.of("222"), ""));
            var rows = f.archive.search("connection-a", "777", "ae2", "", "222", 1, 5);
            assertEquals(1, rows.total());
            assertEquals("9007199254740993", rows.records().getFirst().get("senderId"));
            assertEquals(0, f.archive.search("connection-a", "777", "hello", "", "222", 1, 5).total());
            assertEquals(0, f.archive.search("connection-a", "777", "", "111", "222", 1, 5).total());
        }
    }

    @Test void duplicateDeliveryDoesNotExtendRetentionAndExpiredSourcesCannotBeReported() {
        try (var f = new Fixture()) {
            var e = event("connection-a", "777", "111", "a", "old message", List.of("222"), "");
            f.archive.observe(e); f.clock.advance(Duration.ofDays(8)); f.archive.observe(e);
            assertEquals(0, f.archive.search("connection-a", "777", "", "", "", 1, 5).total());
            assertThrows(IllegalArgumentException.class, () -> f.reports.submit(report("222", "a"), "广告"));
            f.archive.prune("connection-a", "777");
            assertEquals(0, f.support.documents.count(GroupMessageArchiveService.COLLECTION));
        }
    }

    @Test void switchesDefaultOffAndGroupOverrideCanInheritOrDisable() {
        var docs = new ModerationTestSupport.MemoryDocuments();
        var policies = new AutomationPolicyService(docs);
        assertFalse(policies.resolve("connection-a", "777").community().reportsEnabled());
        docs.save("automation-policy-default", "connection-a", Map.of("community", settings(0,0).toDocument()));
        assertTrue(policies.resolve("connection-a", "777").community().reportsEnabled());
        var override = online.yudream.plugin.qqbotautomation.interfaces.support.JsonSupport.read("{\"connectionId\":\"connection-a\",\"channelId\":\"777\",\"community\":{\"reportsEnabled\":false,\"searchEnabled\":false,\"retentionDays\":7,\"reportCooldownSeconds\":60,\"warningMuteThreshold\":0,\"warningMuteSeconds\":600,\"warningKickThreshold\":0}}",
                online.yudream.plugin.qqbotautomation.application.dto.AutomationPolicyOverride.class);
        policies.saveOverride(override);
        assertFalse(policies.resolve("connection-a", "777").community().searchEnabled());
        policies.deleteOverride("connection-a", "777");
        assertTrue(policies.resolve("connection-a", "777").community().searchEnabled());
    }

    @Test void duplicateReportersMergeButNeverBecomeMultipleWarnings() {
        try (var f = new Fixture()) {
            f.source("a"); String id = f.reports.submit(report("222", "a"), "广告").join().get("id").toString();
            f.reports.submit(report("222", "a"), "反复点击").join();
            var caseRow = f.reports.submit(report("333", "a"), "也看到了").join();
            assertEquals(id, caseRow.get("id")); assertEquals(2, caseRow.get("reporterCount"));
            assertEquals(1, f.reports.page("connection-a","777","PENDING",1,10).total());
            var confirmed = f.reports.review("connection-a","777",id,"CONFIRM","确认广告","9007199254740993").join();
            assertEquals(1L, confirmed.get("warningCountAtReview"));
            assertTrue(f.support.invocations.isEmpty());
            var repeated = f.reports.review("connection-a","777",id,"CONFIRM","重试","9007199254740993").join();
            assertEquals(1, ((List<?>) repeated.get("history")).size());
        }
    }

    @Test void rejectsUnverifiableSelfAndCrossGroupSources() {
        try (var f = new Fixture()) {
            f.source("a");
            assertThrows(IllegalArgumentException.class, () -> f.reports.submit(report("111","a"), "自己举报"));
            assertThrows(IllegalArgumentException.class, () -> f.reports.submit(report("222","missing"), "不存在"));
            assertThrows(IllegalArgumentException.class, () -> f.reports.submit(event("connection-a","888","222","r","举报",List.of(),"a"), "跨群引用"));
            String id = f.reports.submit(report("222","a"),"广告").join().get("id").toString();
            assertThrows(IllegalArgumentException.class, () -> f.reports.detail("connection-a","888",id));
            assertThrows(IllegalArgumentException.class, () -> f.reports.review("connection-b","777",id,"CONFIRM","越界","1"));
        }
    }

    @Test void pendingAndDismissedReportsNeverTriggerPunishmentAndRevokeKeepsAudit() {
        try (var f = new Fixture()) {
            f.policy(settings(1,0)); f.source("a");
            String id = f.reports.submit(report("222","a"),"广告").join().get("id").toString();
            assertTrue(f.support.invocations.isEmpty());
            f.reports.review("connection-a","777",id,"DISMISS","没有违规","1").join();
            assertTrue(f.support.invocations.isEmpty());
            assertThrows(IllegalArgumentException.class, () -> f.reports.review("connection-a","777",id,"CONFIRM","反复处理","1"));
            f.source("b"); String second = f.reports.submit(report("333","b"),"广告").join().get("id").toString();
            f.reports.review("connection-a","777",second,"CONFIRM","确认违规","1").join();
            int calls = f.support.invocations.size();
            var revoked = f.reports.review("connection-a","777",second,"REVOKE","误判撤销","1").join();
            assertEquals("REVOKED", revoked.get("status")); assertEquals(calls, f.support.invocations.size());
            assertEquals(2, ((List<?>) revoked.get("history")).size());
        }
    }

    @Test void thresholdExecutesOnceAndPreservesOfficialOpenIds() {
        try (var f = new Fixture()) {
            f.policy(settings(1,0)); f.source("a");
            String id = f.reports.submit(report("222","a"),"广告").join().get("id").toString();
            assertEquals("SUCCEEDED", ((Map<?,?>) f.reports.review("connection-a","777",id,"CONFIRM","确认","1").join().get("action")).get("status"));
            f.reports.review("connection-a","777",id,"CONFIRM","重试","1").join();
            f.source("b"); String id2 = f.reports.submit(report("333","b"),"广告").join().get("id").toString();
            f.reports.review("connection-a","777",id2,"CONFIRM","确认","1").join();
            var calls = f.support.invocations.stream().filter(i -> i.method().equals("set_group_ban")).toList();
            assertEquals(1, calls.size()); assertEquals("111", calls.getFirst().payload().get("user_id"));
            assertEquals("777", calls.getFirst().payload().get("group_id"));
        }
    }

    @Test void protectedOrUnknownMemberRolesFailClosed() {
        for (String role : List.of("admin","owner","")) try (var f = new Fixture()) {
            f.policy(settings(1,0));
            f.support.raw = (method, body) -> CompletableFuture.completedFuture(Map.of("member_role", method.equals("get_group_bot_state") ? "admin" : role));
            f.source("a"); String id = f.reports.submit(report("222","a"),"广告").join().get("id").toString();
            var row = f.reports.review("connection-a","777",id,"CONFIRM","确认","1").join();
            assertEquals("FAILED", ((Map<?,?>) row.get("action")).get("status"));
            assertTrue(f.support.invocations.stream().noneMatch(i -> i.method().equals("set_group_ban")));
        }
    }

    @Test void disabledOrExpiredPlanCannotStartALateAction() {
        for (boolean disable : List.of(true,false)) try (var f = new Fixture()) {
            f.policy(settings(1,0));
            var gate = new CompletableFuture<Map<String,Object>>();
            f.support.raw = (method, body) -> method.equals("get_group_member_info") ? gate : CompletableFuture.completedFuture(Map.of("member_role","admin"));
            f.source("a"); String id = f.reports.submit(report("222","a"),"广告").join().get("id").toString();
            var result = f.reports.review("connection-a","777",id,"CONFIRM","确认","1");
            if (disable) f.policy(CommunitySettings.defaults()); else f.clock.advance(Duration.ofSeconds(30));
            gate.complete(Map.of("member_role","member")); result.join();
            assertTrue(f.support.invocations.stream().noneMatch(i -> i.method().equals("set_group_ban")));
        }
    }

    @Test void changingThresholdOrDurationWhileCheckingRolesCancelsTheOldPlan() {
        for (var changed : List.of(settings(0, 0), new CommunitySettings(true, true, 7, 0, 1, 60, 0))) try (var f = new Fixture()) {
            f.policy(settings(1, 0));
            var gate = new CompletableFuture<Map<String, Object>>();
            f.support.raw = (method, body) -> method.equals("get_group_member_info") ? gate : CompletableFuture.completedFuture(Map.of("member_role", "admin"));
            f.source("a"); String id = f.reports.submit(report("222", "a"), "广告").join().get("id").toString();
            var result = f.reports.review("connection-a", "777", id, "CONFIRM", "确认", "1");
            f.policy(changed); gate.complete(Map.of("member_role", "member"));
            assertEquals("CANCELLED", ((Map<?, ?>) result.join().get("action")).get("status"));
            assertTrue(f.support.invocations.stream().noneMatch(i -> i.method().equals("set_group_ban")));
        }
    }

    @Test void cancellingAfterDispatchRecordsUnknownWithoutRetryingTheAction() {
        try (var f = new Fixture()) {
            f.policy(settings(1, 0));
            var gate = new CompletableFuture<Map<String, Object>>();
            f.support.raw = (method, body) -> method.equals("set_group_ban") ? gate : CompletableFuture.completedFuture(Map.of("member_role", method.equals("get_group_bot_state") ? "admin" : "member"));
            f.source("a"); String id = f.reports.submit(report("222", "a"), "广告").join().get("id").toString();
            var result = f.reports.review("connection-a", "777", id, "CONFIRM", "确认", "1");
            f.reports.close();
            assertEquals("UNKNOWN", ((Map<?, ?>) result.join().get("action")).get("status"));
            assertEquals(1, f.support.invocations.stream().filter(i -> i.method().equals("set_group_ban")).count());
        }
    }

    @Test void abandonedDurableClaimsAreShownAsUnknownAndNeverReplayed() {
        try (var f = new Fixture()) {
            f.policy(settings(1, 0)); f.source("a");
            String id = f.reports.submit(report("222", "a"), "广告").join().get("id").toString();
            f.reports.review("connection-a", "777", id, "CONFIRM", "确认", "1").join();
            var stored = new LinkedHashMap<>(f.support.documents.findById(GroupReportService.COLLECTION, id).orElseThrow());
            stored.put("action", Map.of("status", "PENDING", "at", f.clock.millis()));
            f.support.documents.save(GroupReportService.COLLECTION, id, stored);
            f.clock.advance(Duration.ofSeconds(30));
            assertEquals("UNKNOWN", ((Map<?, ?>) f.reports.detail("connection-a", "777", id).get("action")).get("status"));
            f.reports.review("connection-a", "777", id, "CONFIRM", "重试", "1").join();
            assertEquals(1, f.support.invocations.stream().filter(i -> i.method().equals("set_group_ban")).count());
        }
    }

    @Test void officialKickUsesBatchMemberOpenIdsWhileMilkyUsesIntegers() {
        try (var f = new Fixture()) {
            var moderation = new GroupModerationService(f.support.framework);
            moderation.kick("connection-a","group-openid","member-openid").toCompletableFuture().join();
            var official = f.support.invocations.getLast();
            assertEquals("set_group_kick", official.method());
            assertEquals(List.of("member-openid"), official.payload().get("member_openids"));
            f.support.official = false;
            moderation.kick("connection-a","777","111").toCompletableFuture().join();
            var milky = f.support.invocations.getLast();
            assertEquals("kick_group_member", milky.method()); assertEquals(111L, milky.payload().get("user_id"));
        }
    }

    @Test void notificationUsesConfiguredTargetWithoutLeakingSourceReplyCredentials() {
        try (var f = new Fixture()) {
            f.support.documents.save("automation-policy-default","connection-a",Map.of("community",settings(0,0).toDocument(), "riskAlertGroup",true,"riskAlertGroupChannelId","888"));
            f.source("a"); var row = f.reports.submit(report("222","a"),"广告").join();
            assertEquals("SENT", ((Map<?,?>) row.get("notification")).get("status"));
            assertEquals("888", f.support.messages.getFirst().channelId());
            assertTrue(f.support.messages.getFirst().content().referrer().isEmpty());
        }
    }

    @Test void sameGroupNotificationKeepsPassiveReplyContextAndEscapesArchivedMentions() {
        try (var f = new Fixture()) {
            f.support.documents.save("automation-policy-default", "connection-a", Map.of("community", settings(0, 0).toDocument(), "riskAlertGroup", true, "riskAlertGroupChannelId", "777"));
            f.archive.observe(event("connection-a", "777", "111", "a", "<@222> [CQ:at,qq=333]", List.of("222"), ""));
            f.reports.submit(report("222", "a"), "广告").join();
            var message = f.support.messages.getFirst();
            assertEquals("report-222-a", message.content().referrer().get("msg_id"));
            assertFalse(message.content().content().contains("<@"));
            assertFalse(message.content().content().contains("[CQ:"));
        }
    }

    @Test void whoMentionedMeUsesEventIdentityEvenWithForgedArgumentsAndNoBinding() {
        try (var f = new Fixture(); var commands = new CommunityCommandService(f.support.framework,f.archive,f.reports)) {
            f.archive.observe(event("connection-a","777","111","a","给222的 AE2",List.of("222"),""));
            f.archive.observe(event("connection-a","777","111","b","给333的秘密",List.of("333"),""));
            commands.handle(new PluginCommandContext(report("222","a"),"谁at我",List.of(),null));
            String text = f.support.messages.getLast().content().content();
            assertTrue(text.contains("给222")); assertFalse(text.contains("给333"));
            assertFalse(text.contains("绑定"));
        }
    }

    @Test void managementEndpointsRejectAnonymousAndOrdinaryUsersAndUsePrincipalAsReviewer() {
        try (var f = new Fixture()) {
            var http = new CommunityHttpFacade(f.reports,f.archive,f.support.framework.security());
            var query = Map.of("connectionId",List.of("connection-a"),"channelId",List.of("777"));
            for (PluginPrincipal principal : Arrays.asList(null, new PluginPrincipal(2L,List.of()))) {
                var request = new PluginHttpRequest("GET","/admin/community/messages",Map.of(),query,"",principal);
                assertThrows(SecurityException.class, () -> http.messages(request));
                assertThrows(SecurityException.class, () -> http.participants(request));
                assertThrows(SecurityException.class, () -> http.reports(request));
                assertThrows(SecurityException.class, () -> http.detail(request));
                assertThrows(SecurityException.class, () -> http.review(request));
            }
            f.source("a"); String id=f.reports.submit(report("222","a"),"广告").join().get("id").toString();
            var request = new PluginHttpRequest("POST","/admin/community/review",Map.of(),Map.of(),
                    "{\"connectionId\":\"connection-a\",\"channelId\":\"777\",\"id\":\""+id+"\",\"action\":\"CONFIRM\",\"note\":\"确认\"}",
                    new PluginPrincipal(9007199254740993L,List.of("plugin:qqbot-automation:manage")));
            http.review(request);
            var history = (List<?>) f.reports.detail("connection-a","777",id).get("history");
            assertEquals("9007199254740993", ((Map<?,?>) history.getFirst()).get("operatorId"));
        }
    }

    @Test void policySaveKeepsCommunitySettingsAndNullOverridesInherit() {
        try (var f = new Fixture()) {
            var saved = f.support.policies.saveDefaults(f.support.policies.getDefaults("connection-a"));
            assertTrue(saved.community().reportsEnabled());
            assertTrue(f.support.policies.resolve("connection-a","777").community().searchEnabled());
            var override = online.yudream.plugin.qqbotautomation.interfaces.support.JsonSupport.read("{\"connectionId\":\"connection-a\",\"channelId\":\"777\"}", online.yudream.plugin.qqbotautomation.application.dto.AutomationPolicyOverride.class);
            f.support.policies.saveOverride(override);
            assertTrue(f.support.policies.resolve("connection-a","777").community().reportsEnabled());
        }
    }

    @Test void recallKeepsOriginalContentAndSearchableByMemberAndCategory() {
        try (var f = new Fixture()) {
            f.archive.observe(event("connection-a", "777", "9007199254740993", "m1", "违规宣传内容", List.of(), ""));
            f.archive.observe(event("connection-a", "777", "222", "m2", "普通文本", List.of("9007199254740993"), ""));
            f.archive.observe(image("connection-a", "777", "222", "m3"));
            assertTrue(f.archive.observeRecall(recall("777", "m1", "", "333")));
            var hit = f.archive.search("connection-a", "777", "违规宣传", "", "", "", "", "", 1, 5);
            assertEquals(1, hit.total());
            assertEquals(true, hit.records().getFirst().get("recalled"));
            assertEquals("333", hit.records().getFirst().get("recalledBy"));
            assertEquals(1, f.archive.search("connection-a", "777", "", "", "", "", "", "TRUE", 1, 5).total());
            assertEquals(2, f.archive.search("connection-a", "777", "", "", "", "", "", "FALSE", 1, 5).total());
            assertEquals(1, f.archive.search("connection-a", "777", "", "", "", "m1", "", "", 1, 5).total());
            assertEquals(1, f.archive.search("connection-a", "777", "9007199254740993", "", "", "", "", "", 1, 5).total());
            assertEquals(1, f.archive.search("connection-a", "777", "", "", "", "", "image", "", 1, 5).total());
            var members = f.archive.participants("connection-a", "777");
            var owner = members.stream().filter(m -> "9007199254740993".equals(m.get("id"))).findFirst().orElseThrow();
            assertEquals(1, ((Number) owner.get("messageCount")).intValue());
            assertEquals(1, ((Number) owner.get("recalledCount")).intValue());
        }
    }

    private static PluginEvent recall(String group, String messageId, String sequence, String operator) {
        var data = new LinkedHashMap<String, Object>();
        data.put("message_scene", "group"); data.put("group_id", group);
        data.put("message_id", messageId); data.put("message_seq", sequence); data.put("operator_id", operator);
        return new PluginEvent("", "group_message_recall", "milky", operator, group, null, null, null,
                Map.of("message_scene", "group"), "group_message_recall", data, "connection-a", "bot", messageId);
    }
    private static PluginEvent image(String connection, String group, String sender, String id) {
        var data = new LinkedHashMap<String, Object>();
        data.put("message_scene", "group"); data.put("group_id", group); data.put("message_seq", id);
        data.put("segments", List.of(Map.of("type", "image", "data", Map.of("file", "a.png"))));
        return new PluginEvent("", "message_receive", "milky", sender, group, null, null, null,
                Map.of("mentionSelf", false, "message_scene", "group"), "message_receive", data, connection, "bot", id);
    }
    private static CommunitySettings settings(int mute, int kick) { return new CommunitySettings(true,true,7,0,mute,20,kick); }
    private static PluginEvent report(String sender, String source) { return event("connection-a","777",sender,"report-"+sender+"-"+source,"举报",List.of(),source); }
    private static PluginEvent event(String connection, String group, String sender, String id, String content, List<String> mentions, String reply) {
        return new PluginEvent("","message_receive","milky",sender,group,content,null,null,
                Map.of("mentions",mentions,"replyMessageId",reply,"senderNickname","成员"+sender,"message_scene","group"),
                "message_receive",Map.of("message_scene","group","group_id",group),connection,"bot",id);
    }
    private static final class MutableClock extends Clock {
        private Instant instant=Instant.parse("2026-11-02T12:00:00Z");
        void advance(Duration duration) { instant=instant.plus(duration); }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return instant; }
    }
    private static final class Fixture implements AutoCloseable {
        final ModerationTestSupport support = new ModerationTestSupport();
        final MutableClock clock = new MutableClock();
        final GroupMessageArchiveService archive = new GroupMessageArchiveService(support.documents,support.policies,clock,false);
        final GroupNotificationService notifications = new GroupNotificationService(support.framework);
        final GroupReportService reports = new GroupReportService(support.policies,archive,support.documents,support.framework,new GroupModerationService(support.framework),notifications,clock);
        Fixture() {
            policy(settings(0,0));
            support.documents.save("automation-policy-default","connection-b",Map.of("community",settings(0,0).toDocument()));
            support.raw=(method,body)->CompletableFuture.completedFuture(Map.of("member_role",method.equals("get_group_bot_state")?"admin":"member"));
        }
        void policy(CommunitySettings settings) { support.documents.save("automation-policy-default","connection-a",Map.of("community",settings.toDocument())); }
        void source(String id) { archive.observe(event("connection-a","777","111",id,"需要复核的消息",List.of(),"")); }
        public void close() { reports.close(); notifications.close(); archive.close(); }
    }
}
