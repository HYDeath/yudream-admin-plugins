package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageResult;
import online.yudream.plugin.qqbotautomation.application.dto.ActivityPolicy;
import online.yudream.plugin.qqbotautomation.application.dto.ActivityRun;
import online.yudream.plugin.qqbotautomation.infrastructure.activity.ActivityStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import static online.yudream.plugin.qqbotautomation.application.service.ActivityTestSupport.event;
import static org.junit.jupiter.api.Assertions.*;

class GroupActivityServiceTest {
    private static final long DAY = 86_400_000L;

    @Test void groupOverrideIsIsolatedAndCanResumeInheritance() {
        try (var f = new ActivityTestSupport()) {
            f.policies.save(f.policy("a", "", true, true, List.of("1"), "09:00", "UTC"));
            assertTrue(f.policies.resolve("a", "100").whitelistMode());
            f.policies.save(f.policy("a", "100", false, false, List.of(), "10:30", "Asia/Shanghai"));
            assertFalse(f.policies.resolve("a", "100").enabled());
            assertTrue(f.policies.resolve("a", "200").enabled());
            assertFalse(f.policies.resolve("b", "100").enabled());
            f.policies.inherit("a", "100");
            assertTrue(f.policies.resolve("a", "100").whitelistMode());
            assertEquals("100", f.policies.resolve("a", "100").channelId());
        }
    }

    @Test void invalidTimeZoneThresholdAndTemplateAreRejected() {
        try (var f = new ActivityTestSupport()) {
            assertThrows(IllegalArgumentException.class, () -> f.policies.save(f.policy("a", "100", true, false, List.of(), "25:00", "UTC")));
            assertThrows(IllegalArgumentException.class, () -> f.policies.save(f.policy("a", "100", true, false, List.of(), "09:00", "No/SuchZone")));
            assertThrows(IllegalArgumentException.class, () -> f.policies.save(new ActivityPolicy("a", "100", true, false, List.of(), "09:00", "UTC", Double.NaN, 90, "{nickname}")));
            assertThrows(IllegalArgumentException.class, () -> f.policies.save(new ActivityPolicy("a", "100", true, false, List.of(), "09:00", "UTC", 1, 90, "{secret}")));
        }
    }

    @Test void recordsNonTextMessagesWithLongStringIdsAndSeparatesConnections() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.enable("b", "100");
            f.service.handle(event("a", "100", "9007199254740993", "group"));
            var rows = rows(f, "a", "100");
            assertEquals("9007199254740993", rows.getFirst().id());
            assertEquals("ACTIVE", rows.getFirst().status());
            assertTrue(rows(f, "b", "100").isEmpty());
            assertEquals(1, f.documents.count(ActivityStore.MEMBERS));
        }
    }

    @Test void ignoresPrivateMessagesBotMessagesDisabledGroupsAndClosedService() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100");
            f.service.handle(event("a", "100", "1", "friend"));
            f.service.handle(event("a", "100", "999", "group"));
            f.service.handle(event("a", "200", "1", "group"));
            f.service.close();
            f.service.handle(event("a", "100", "1", "group"));
            assertEquals(0, f.documents.count(ActivityStore.MEMBERS));
        }
    }

    @Test void rosterCoversSilentMembersWithoutInventingLastSeenTime() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.roster("a", "100", "1", 0);
            f.service.synchronize("a", "100");
            assertEquals("UNOBSERVED", rows(f, "a", "100").getFirst().status());
            assertEquals("", rows(f, "a", "100").getFirst().lastSeenAt());
            f.clock.advance(DAY);
            assertEquals("INACTIVE", rows(f, "a", "100").getFirst().status());
            assertEquals("", rows(f, "a", "100").getFirst().lastSeenAt());
        }
    }

    @Test void importsRealPlatformLastSeenAndWhitelistFiltersReportOnly() {
        try (var f = new ActivityTestSupport()) {
            f.policies.save(f.policy("a", "100", true, true, List.of("1"), "09:00", "UTC"));
            f.roster("a", "100", "1", f.clock.millis() - 2 * DAY);
            f.service.synchronize("a", "100");
            f.service.handle(event("a", "100", "2", "group"));
            assertEquals(1, rows(f, "a", "100").size());
            assertEquals("PLATFORM", rows(f, "a", "100").getFirst().lastSeenSource());
            f.enable("a", "100");
            assertEquals(2, rows(f, "a", "100").size());
        }
    }

    @Test void staleRosterDoesNotRegressObservedMessageOrMemberAlias() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.service.handle(event("a", "100", "1", "group"));
            f.service.alias("a", "100", "1", "自定义昵称");
            f.roster("a", "100", "1", f.clock.millis() - 2 * DAY);
            f.service.synchronize("a", "100");
            assertEquals("ACTIVE", rows(f, "a", "100").getFirst().status());
            assertEquals("自定义昵称", rows(f, "a", "100").getFirst().nickname());
            assertEquals("MESSAGE", rows(f, "a", "100").getFirst().lastSeenSource());
        }
    }

    @Test void queryFiltersAndTotalsUseTheWholeGroupBeforePagination() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100");
            for (int i = 0; i < 23; i++) f.service.handle(event("a", "100", "10" + i, "group"));
            var page = f.service.page("a", "100", "", "ACTIVE", 3, 10);
            assertEquals(23, page.get("total"));
            assertEquals(3, ((List<?>) page.get("records")).size());
            assertEquals(1, f.service.page("a", "100", "昵称1012", "", 1, 10).get("total"));
            assertEquals(0, f.service.page("b", "100", "", "", 1, 10).get("total"));
            assertEquals(0, ((List<?>) f.service.page("a", "100", "", "", Integer.MAX_VALUE, 100).get("records")).size());
        }
    }

    @Test void dailyScheduleHonorsTimeZoneAndPersistsDedupAcrossRestart() {
        try (var f = new ActivityTestSupport()) {
            f.clock.at("2026-11-02T13:59:00Z");
            f.policies.save(f.policy("a", "100", true, false, List.of(), "09:00", "America/New_York"));
            f.roster("a", "100", "1", f.clock.millis() - 3 * DAY);
            f.service.tick(); assertTrue(f.sent.isEmpty());
            f.clock.advance(60_000); f.service.tick();
            assertEquals(1, f.sent.size());
            assertEquals("SENT", runs(f).getFirst().status());
            f.restart().tick(); assertEquals(1, f.sent.size());
            f.clock.advance(DAY); f.service.tick(); assertEquals(2, f.sent.size());
        }
    }

    @Test void explicitFailuresRetryWithBackoffAndStopAfterThreeAttempts() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.roster("a", "100", "1", f.clock.millis() - 2 * DAY);
            f.delivery = () -> CompletableFuture.failedFuture(new IllegalStateException("not delivered"));
            f.service.tick(); f.service.tick(); assertEquals(1, f.sent.size());
            f.clock.advance(60_000); f.service.tick(); assertEquals(2, f.sent.size());
            f.clock.advance(120_000); f.service.tick(); f.clock.advance(300_000); f.service.tick();
            assertEquals(3, f.sent.size()); assertEquals(3, runs(f).getFirst().attempts());
            assertEquals("FAILED", runs(f).getFirst().status());
        }
    }

    @Test void uncertainTimeoutNeverAutomaticallyRetries() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.roster("a", "100", "1", f.clock.millis() - 2 * DAY);
            f.delivery = () -> CompletableFuture.failedFuture(new TimeoutException());
            f.service.tick(); assertEquals("UNKNOWN", runs(f).getFirst().status());
            f.clock.advance(300_000); f.restart().tick(); assertEquals(1, f.sent.size());
        }
    }

    @Test void failureToPersistSuccessfulDeliveryDoesNotTriggerDuplicate() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.roster("a", "100", "1", f.clock.millis() - 2 * DAY);
            f.documents.failSentOnce = true;
            f.service.tick(); assertEquals("UNKNOWN", runs(f).getFirst().status());
            f.clock.advance(300_000); f.restart().tick(); assertEquals(1, f.sent.size());
        }
    }

    @Test void degradedOrEmptyDeliveryIsNotReportedAsSuccess() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.roster("a", "100", "1", f.clock.millis() - 2 * DAY);
            f.delivery = () -> CompletableFuture.completedFuture(new PluginMessageResult(List.of(), true, true));
            f.service.tick(); assertEquals("FAILED", runs(f).getFirst().status());
        }
    }

    @Test void manualQueryDoesNotChangeDailyRunAndResetStaysWithinItsGroup() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.enable("a", "200");
            f.roster("a", "100", "1", f.clock.millis() - 2 * DAY);
            f.roster("a", "200", "2", f.clock.millis() - 2 * DAY);
            f.service.tick(); assertEquals(2, f.documents.count(ActivityStore.RUNS));
            f.service.queryCommand(new PluginCommandContext(event("a", "100", "1", "group"), "聊天检测", List.of(), 1L));
            assertEquals(2, f.documents.count(ActivityStore.RUNS));
            f.service.reset("a", "100"); f.service.tick();
            assertEquals(2, runs(f).size());
            assertEquals(1, ((List<?>) f.service.runs("a", "200", 1, 100).get("records")).size());
        }
    }

    @Test void departedMembersAreHiddenAndCleanedWhileCurrentSilentMembersStay() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.roster("a", "100", "1", 0);
            f.service.synchronize("a", "100");
            f.rosters.put("a:100", List.of()); f.service.synchronize("a", "100");
            assertTrue(rows(f, "a", "100").isEmpty());
            f.service.handle(event("a", "100", "2", "group"));
            f.clock.advance(91 * DAY); f.service.cleanup();
            assertEquals(1, f.documents.count(ActivityStore.MEMBERS));
            assertEquals("2", rows(f, "a", "100").getFirst().id());
        }
    }

    @Test void restartDoesNotResendAnInterruptedSendButCanRetryAnInterruptedCheck() {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.roster("a", "100", "1", f.clock.millis() - 2 * DAY);
            String id = ActivityStore.key("a", "100", "2026-11-02", "09:00", "UTC");
            var interrupted = new ActivityRun(id, ActivityStore.key("a", "100"), "a", "100", "SCHEDULED", "2026-11-02", "09:00", "UTC",
                    "SENDING", 1, f.clock.millis(), f.clock.millis(), 0, 1, "", List.of());
            f.store.save(ActivityStore.RUNS, id, interrupted);
            f.restart().tick();
            assertEquals("UNKNOWN", runs(f).getFirst().status()); assertTrue(f.sent.isEmpty());
            f.store.save(ActivityStore.RUNS, id, interrupted.state("CHECKING", f.clock.millis(), 0, 0, "", List.of()));
            f.restart().tick();
            assertEquals("SENT", runs(f).getFirst().status()); assertEquals(1, f.sent.size());
        }
    }

    @Test void manualBroadcastQueuesASeparateRunWithoutConsumingTheDailySchedule() throws Exception {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.roster("a", "100", "1", f.clock.millis() - 2 * DAY);
            var receipt = f.service.broadcast("a", "100");
            assertEquals("QUEUED", receipt.status());
            long deadline = System.nanoTime() + 2_000_000_000L;
            while (!f.store.find(ActivityStore.RUNS, receipt.id(), ActivityRun.class).orElseThrow().status().equals("SENT") && System.nanoTime() < deadline)
                Thread.sleep(5);
            assertEquals("SENT", f.store.find(ActivityStore.RUNS, receipt.id(), ActivityRun.class).orElseThrow().status());
            f.service.tick();
            assertEquals(2, runs(f).size()); assertEquals(2, f.sent.size());
        }
    }

    @SuppressWarnings("unchecked") private static List<GroupActivityService.MemberView> rows(ActivityTestSupport f, String connection, String group) {
        return (List<GroupActivityService.MemberView>) f.service.page(connection, group, "", "", 1, 100).get("records");
    }
    @SuppressWarnings("unchecked") private static List<ActivityRun> runs(ActivityTestSupport f) {
        return (List<ActivityRun>) f.service.runs("a", "100", 1, 100).get("records");
    }
}
