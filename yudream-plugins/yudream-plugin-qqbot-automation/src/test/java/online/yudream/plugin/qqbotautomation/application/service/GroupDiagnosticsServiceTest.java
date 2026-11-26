package online.yudream.plugin.qqbotautomation.application.service;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;

class GroupDiagnosticsServiceTest {
    @Test void reproducesLiveDisabledPoliciesAndOrdinaryMemberWithoutWritingOrModerating() {
        var f = new ModerationTestSupport();
        f.raw = (m, p) -> m.equals("get_group_bot_state")
                ? CompletableFuture.completedFuture(Map.of("member_role", "member", "recv_msg_setting", "all"))
                : CompletableFuture.failedFuture(new IllegalStateException("机器人不是群管理员"));
        try (var diagnostics = new GroupDiagnosticsService(f.policies, f.framework)) {
            var result = diagnostics.inspect("connection-a", "777").join();
            assertEquals("member", result.botRole()); assertEquals("all", result.receiveMessages());
            assertFalse(result.joinRequestsReadable());
            assertTrue(result.issues().stream().anyMatch(s -> s.contains("管理员")));
            assertTrue(result.issues().contains("入群验证未开启。"));
            assertTrue(result.issues().contains("风险监测未开启，群消息不会送检。"));
            assertTrue(result.issues().contains("自动禁言未开启。"));
        }
        assertEquals(List.of("get_group_bot_state", "get_group_join_requests"), f.invocations.stream().map(ModerationTestSupport.Invocation::method).toList());
        assertTrue(f.messages.isEmpty()); assertEquals(0, f.documents.count("automation-policy-default"));
    }

    @Test void surfacesRestrictedMessagesAndCancelsOnUnload() {
        var f = new ModerationTestSupport();
        f.raw = (m, p) -> CompletableFuture.completedFuture(m.equals("get_group_bot_state") ? Map.of("member_role", "admin", "recv_msg_setting", "only_mention") : Map.of());
        var diagnostics = new GroupDiagnosticsService(f.policies, f.framework);
        var result = diagnostics.inspect("connection-a", "777").join();
        assertTrue(result.joinRequestsReadable());
        assertTrue(result.issues().stream().anyMatch(s -> s.contains("全部群消息")));
        var pending = new ArrayList<CompletableFuture<Map<String, Object>>>();
        f.raw = (m, p) -> { var future = new CompletableFuture<Map<String, Object>>(); pending.add(future); return future; };
        diagnostics.inspect("connection-a", "777"); diagnostics.close();
        assertTrue(pending.stream().allMatch(CompletableFuture::isCancelled));
        assertThrows(IllegalStateException.class, () -> diagnostics.inspect("connection-a", "777"));
    }
}
