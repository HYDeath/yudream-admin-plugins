package online.yudream.plugin.qqrobot.application.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingConnection;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingRawService;
import org.junit.jupiter.api.Test;

class GroupMembershipCheckTest {
    static final PluginMessagingConnection ONEBOT = new PluginMessagingConnection("nap", "nap", "qq", "10001", "onebot");
    static final PluginMessagingConnection MILKY = new PluginMessagingConnection("milky", "milky", "qq", "10002", "milky");
    static final PluginMessagingConnection OFFICIAL = new PluginMessagingConnection("off", "off", "qq", "app", "official");

    /** connectionId:groupId → 响应；缺省为失败。 */
    final Map<String, Map<String, Object>> responses = new HashMap<>();
    final PluginMessagingRawService raw = (connection, method, payload) -> {
        var response = responses.get(connection + ":" + payload.get("group_id"));
        if (!"get_group_member_list".equals(method) || !Boolean.TRUE.equals(payload.get("no_cache")) || response == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("not in this group"));
        }
        return CompletableFuture.completedFuture(response);
    };

    GroupMembershipCheck check(List<String> groups, List<PluginMessagingConnection> connections, Set<String> qqs) {
        return new GroupMembershipCheck(() -> groups, () -> connections, owner -> qqs, raw, null);
    }

    static Map<String, Object> onebot(String... members) {
        return Map.of("status", "ok", "retcode", 0, "data",
                java.util.Arrays.stream(members).map(id -> Map.of("user_id", Long.parseLong(id))).toList());
    }

    @Test void memberOfAnyConfiguredGroupIsInGroup() {
        responses.put("nap:111111", onebot("20001", "20002"));
        responses.put("nap:222222", onebot("30003"));
        assertEquals(Status.IN_GROUP, check(List.of("111111", "222222"), List.of(ONEBOT), Set.of("30003")).status("1"));
    }

    @Test void milkyMembersShapeAndSecondConnectionAreUsed() {
        responses.put("milky:111111", Map.of("status", "ok", "data", Map.of("members", List.of(Map.of("user_id", "40004")))));
        assertEquals(Status.IN_GROUP, check(List.of("111111"), List.of(ONEBOT, MILKY), Set.of("40004")).status("1"));
    }

    @Test void completeRostersWithoutTheQqAreNotInGroup() {
        responses.put("nap:111111", onebot("20001"));
        responses.put("nap:222222", onebot("20002"));
        assertEquals(Status.NOT_IN_GROUP, check(List.of("111111", "222222"), List.of(ONEBOT), Set.of("99999")).status("1"));
        assertEquals(Status.NOT_IN_GROUP, check(List.of("111111"), List.of(ONEBOT), Set.of()).status("1"));
    }

    @Test void anyUncheckableGroupFailsClosed() {
        responses.put("nap:111111", onebot("20001"));
        assertEquals(Status.UNKNOWN, check(List.of("111111", "222222"), List.of(ONEBOT), Set.of("99999")).status("1"));
        responses.put("nap:333333", Map.of("status", "failed", "retcode", 100, "data", List.of()));
        assertEquals(Status.UNKNOWN, check(List.of("333333"), List.of(ONEBOT), Set.of("99999")).status("1"));
    }

    @Test void noGroupsOrOnlyOfficialConnectionsAreUnknown() {
        responses.put("off:111111", onebot("20001"));
        assertEquals(Status.UNKNOWN, check(List.of("111111"), List.of(OFFICIAL), Set.of("20001")).status("1"));
        assertEquals(Status.UNKNOWN, check(List.of(), List.of(ONEBOT), Set.of("20001")).status("1"));
    }
}
