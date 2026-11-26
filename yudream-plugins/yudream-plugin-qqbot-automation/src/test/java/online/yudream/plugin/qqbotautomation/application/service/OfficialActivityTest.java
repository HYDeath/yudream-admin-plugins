package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.plugin.qqbotautomation.application.dto.ActivityMemberState;
import online.yudream.plugin.qqbotautomation.infrastructure.activity.ActivityStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class OfficialActivityTest {
    private static final String GROUP = "ABCD0123456789abcdef0123456789ABCD";
    private static final String MEMBER = "MEMBER_OPENID_9007199254740993";
    private static final long DAY = 86_400_000L;

    @Test void officialOpenIdsAndNormalizedNicknamesAreObservedWithoutMixingConnectionsOrPrivateMessages() {
        try (var f = new ActivityTestSupport()) {
            f.enable("official", GROUP);
            f.enable("a", GROUP);
            f.service.handle(event("group"));
            f.service.handle(event("friend"));
            var member = rows(f).getFirst();
            assertEquals(MEMBER, member.id());
            assertEquals("官方昵称", member.nickname());
            assertEquals("MESSAGE", member.lastSeenSource());
            assertEquals(1, f.documents.count(ActivityStore.MEMBERS));
            assertEquals(0, f.service.page("a", GROUP, "", "", 1, 10).get("total"));
            assertTrue(f.directory.connections().stream().anyMatch(item -> item.id().equals("official")));
            assertFalse(f.directory.connections().stream().anyMatch(item -> item.id().equals("other")));
        }
    }

    @Test void followsOpaqueOfficialCursorAndSkipsBotsWithoutInventingHistoricalSpeech() throws Exception {
        try (var f = new ActivityTestSupport()) {
            f.officialApi = method -> CompletableFuture.completedFuture(method.contains("cursor=")
                    ? Map.of("data", Map.of("members", List.of(Map.of("member_openid", "B", "username", "第二页")), "next_cursor", ""))
                    : Map.of("members", List.of(Map.of("member_openid", MEMBER, "username", "第一页", "last_sent_time", 1234567),
                            Map.of("member_openid", "ROBOT", "username", "机器人", "bot", true)), "next_cursor", "cursor+/="));
            var roster = f.directory.members("official", GROUP);
            assertTrue(roster.complete());
            assertEquals(2, roster.members().size());
            assertEquals("第一页", roster.members().getFirst().nickname());
            assertTrue(roster.members().stream().allMatch(member -> member.lastSeenAt() == 0));
            assertEquals(List.of("GET /v2/groups/" + GROUP + "/members", "GET /v2/groups/" + GROUP + "/members?cursor=cursor%2B%2F%3D"), f.officialCalls);
        }
    }

    @Test void missingPermissionUsesCachedMembersAndKeepsObservedMembersAndAliases() {
        try (var f = new ActivityTestSupport()) {
            f.enable("official", GROUP);
            f.service.handle(event("group"));
            f.service.alias("official", GROUP, MEMBER, "备注");
            f.rosters.put("official:" + GROUP, List.of(Map.of("user_id", "OTHER_OPENID", "nickname", "缓存成员")));
            var state = f.service.synchronize("official", GROUP);
            assertFalse(state.rosterWarning().isBlank());
            assertEquals("", state.syncError());
            assertEquals(2, rows(f).size());
            assertTrue(rows(f).stream().anyMatch(row -> row.id().equals(MEMBER) && row.nickname().equals("备注") && row.lastSeenSource().equals("MESSAGE")));
            assertEquals(state.rosterWarning(), f.service.page("official", GROUP, "", "", 1, 10).get("rosterWarning"));
        }
    }

    @Test void interruptedPaginationDoesNotRemoveMembersMissingFromThePartialResult() {
        try (var f = new ActivityTestSupport()) {
            f.enable("official", GROUP);
            f.service.handle(event("group"));
            f.officialApi = method -> method.contains("cursor=")
                    ? CompletableFuture.failedFuture(new IllegalStateException("rate limited"))
                    : CompletableFuture.completedFuture(Map.of("members", List.of(Map.of("member_openid", "FIRST_PAGE")), "next_cursor", "next"));
            f.service.synchronize("official", GROUP);
            assertEquals(2, rows(f).size());
            assertTrue(rows(f).stream().anyMatch(row -> row.id().equals(MEMBER)));
        }
    }

    @Test void repeatedOrMissingCursorCannotClaimACompleteRoster() throws Exception {
        try (var f = new ActivityTestSupport()) {
            f.officialApi = method -> CompletableFuture.completedFuture(Map.of("members", List.of(Map.of("member_openid", MEMBER)), "next_cursor", "same"));
            assertFalse(f.directory.members("official", GROUP).complete());
            assertEquals(3, f.officialCalls.size()); // Two pages plus a safe cache fallback.
            f.officialApi = method -> CompletableFuture.completedFuture(Map.of("members", List.of()));
            assertFalse(f.directory.members("official", GROUP).complete());
        }
    }

    @Test void onlyACompleteOfficialRosterCanMarkDepartedMembersAbsent() {
        try (var f = new ActivityTestSupport()) {
            f.enable("official", GROUP);
            f.service.handle(event("group"));
            f.officialApi = method -> CompletableFuture.completedFuture(Map.of("members", List.of(), "next_cursor", ""));
            f.service.synchronize("official", GROUP);
            assertTrue(rows(f).isEmpty());
            var stored = f.store.all(ActivityStore.MEMBERS, ActivityMemberState.class).getFirst();
            assertFalse(stored.present());
        }
    }

    @Test void dailyOfficialBroadcastUsesObservationWordingAndPersistsDeliveryDeduplication() {
        try (var f = new ActivityTestSupport()) {
            f.enable("official", GROUP);
            f.service.handle(event("group"));
            f.clock.advance(2 * DAY);
            f.service.tick();
            assertEquals(1, f.sent.size());
            var message = f.sent.getFirst();
            assertEquals("official", message.connectionId());
            assertEquals(GROUP, message.channelId());
            assertTrue(message.content().content().contains("不代表成员真实未发言"));
            assertTrue(message.content().content().contains("未观察到发言"));
            f.restart().tick();
            assertEquals(1, f.sent.size());
        }
    }

    @Test void officialQueryPreservesPassiveReplyIdsAndDoesNotConsumeTheSchedule() {
        try (var f = new ActivityTestSupport()) {
            f.enable("official", GROUP);
            f.service.handle(event("group"));
            f.service.queryCommand(new PluginCommandContext(event("group"), "聊天检测", List.of(), 1L));
            assertEquals("official-msg", f.sent.getFirst().content().referrer().get("msg_id"));
            assertTrue(f.sent.getFirst().content().content().contains("已知成员"));
            assertEquals(0, f.documents.count(ActivityStore.RUNS));
        }
    }

    @Test void officialDeliveryDeniedIsRecordedAsFailureWithPermissionGuidance() {
        try (var f = new ActivityTestSupport()) {
            f.enable("official", GROUP);
            f.service.handle(event("group"));
            f.clock.advance(2 * DAY);
            f.delivery = () -> CompletableFuture.failedFuture(new IllegalStateException("permission denied"));
            f.service.tick();
            var run = (online.yudream.plugin.qqbotautomation.application.dto.ActivityRun)
                    ((List<?>) f.service.runs("official", GROUP, 1, 10).get("records")).getFirst();
            assertEquals("FAILED", run.status());
            assertTrue(run.error().contains("主动推送"));
        }
    }

    private static PluginEvent event(String scene) {
        return new PluginEvent("", "message_receive", "milky", MEMBER, GROUP, "", null, null,
                Map.of("message_scene", scene, "msg_id", "official-msg"), "message_receive",
                Map.of("message_scene", scene, "native_type", "GROUP_AT_MESSAGE_CREATE", "sender_nickname", "官方昵称"),
                "official", "997", "official-msg");
    }

    @SuppressWarnings("unchecked") private static List<GroupActivityService.MemberView> rows(ActivityTestSupport f) {
        return (List<GroupActivityService.MemberView>) f.service.page("official", GROUP, "", "", 1, 100).get("records");
    }
}
