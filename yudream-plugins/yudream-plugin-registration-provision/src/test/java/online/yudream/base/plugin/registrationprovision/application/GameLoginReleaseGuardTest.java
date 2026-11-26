package online.yudream.base.plugin.registrationprovision.application;

import online.yudream.base.plugin.skin.api.PluginSkinProfile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** BUG-012：仍有 YGLogin 主号/小号映射或游戏档案的官网角色不得被释放（合成数据，不连真实库）。 */
class GameLoginReleaseGuardTest {
    static final String ALT_UUID = "0123456789abcdef0123456789abcdef";
    final List<String> lookups = new ArrayList<>();

    GameLoginReleaseGuard guard(boolean configured, Set<String> logins) {
        return new GameLoginReleaseGuard(() -> configured, uuid -> { lookups.add(uuid); return logins.contains(uuid); });
    }

    static PluginSkinProfile profile(String uuid) {
        return new PluginSkinProfile(uuid, "S1AltRole", "1001", null, null, 0L);
    }

    @Test void blocksRoleThatStillHasGameLogin() {
        var reason = guard(true, Set.of(ALT_UUID)).releaseBlockedReason(profile(ALT_UUID));
        assertEquals(Optional.of(GameLoginReleaseGuard.REASON), reason);
        assertEquals(List.of(ALT_UUID), lookups);
    }

    @Test void allowsRoleWithoutGameLogin() {
        assertTrue(guard(true, Set.of()).releaseBlockedReason(profile(ALT_UUID)).isEmpty());
    }

    @Test void nodeWithoutYgLoginNeverBlocksOrQueries() {
        assertTrue(guard(false, Set.of(ALT_UUID)).releaseBlockedReason(profile(ALT_UUID)).isEmpty());
        assertTrue(lookups.isEmpty());
    }

    @Test void lookupFailurePropagatesSoSkinFailsClosed() {
        var failing = new GameLoginReleaseGuard(() -> true, uuid -> { throw new IllegalStateException("游戏档案暂时无法核对，请稍后重试"); });
        assertThrows(IllegalStateException.class, () -> failing.releaseBlockedReason(profile(ALT_UUID)));
    }
}
