package online.yudream.base.plugin.registrationprovision.application;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

/** 每个官网账号最多两个游戏 ID，对真实 MySQL 跑（条件同 {@link GameLoginLockDbIT}）。只写测试专用数据并清理。 */
@EnabledIfSystemProperty(named = "yglogin.it.admin", matches = ".+")
class GameIdLimitDbIT {
    static final String OWNER = "899000000000000021";
    static final Set<String> FREED = new HashSet<>();

    static String uuid(int index) { return "d%031x".formatted(index); }

    static void clean(Connection db) throws Exception {
        GameLoginLockDbIT.exec(db, "DELETE FROM user_profiles WHERE uniqueId LIKE 'd0000000000000000000000000000%'");
        GameLoginLockDbIT.exec(db, "DELETE FROM website_primary_profiles WHERE owner_id='" + OWNER + "'");
        GameLoginLockDbIT.exec(db, "DELETE FROM website_alt_profiles WHERE owner_id='" + OWNER + "'");
    }

    static void row(Connection db, boolean primary, int index, String mapped) throws Exception {
        GameLoginLockDbIT.exec(db, "INSERT INTO website_" + (primary ? "primary" : "alt") + "_profiles VALUES ('" + OWNER + "','" + uuid(index) + "','" + mapped + "')");
        GameLoginLockDbIT.exec(db, "INSERT INTO user_profiles(uniqueId,lastNickname,hashedPassword) VALUES ('" + uuid(index) + "','LimitIt" + index + "','x')");
    }

    static YgLoginProfiles profiles() { return new YgLoginProfiles(FREED::contains); }

    static void alt(int index) { profiles().provisionAlt(OWNER, uuid(index), "LimitIt" + index, "synthetic-pass-" + index, false); }

    static List<String> names() { return profiles().occupying(OWNER).stream().map(YgLoginProfiles.RoleMapping::name).toList(); }

    static void refused(Runnable action) {
        assertEquals(YgLoginProfiles.LIMIT_REACHED, assertThrows(IllegalStateException.class, action::run).getMessage());
    }

    @Test
    void mainPlusOneAltIsTheLimit() throws Exception {
        try (Connection db = new GameLoginLockDbIT().admin()) {
            clean(db);
            FREED.clear();
            try {
                profiles().create(OWNER, uuid(1), "LimitIt1", "synthetic-pass-1", false);
                alt(2);
                alt(2); // 重复提交不受影响
                refused(() -> alt(3));
                assertEquals(List.of("LimitIt1", "LimitIt2"), names());
                assertNull(GameLoginLockDbIT.q(db, "SELECT lastNickname FROM user_profiles WHERE uniqueId='" + uuid(3) + "'"), "被拒时不留档案");

                // 退群停用仍占名额；解绑停用让出名额，占满后原小号不能再开通
                profiles().revokeAlt(OWNER, uuid(2));
                refused(() -> alt(3));
                FREED.add(uuid(2));
                alt(3);
                refused(() -> profiles().reopen(OWNER, uuid(2), "LimitIt2", "synthetic-pass-9", true, "", ""));
                assertEquals(List.of("LimitIt1", "LimitIt3"), names());
                assertTrue(profiles().overLimit().isEmpty());
            } finally {
                clean(db);
            }
        }
    }

    @Test
    void existingOverLimitAccountIsReportedAndKeptButCannotGrow() throws Exception {
        try (Connection db = new GameLoginLockDbIT().admin()) {
            clean(db);
            FREED.clear();
            try {
                row(db, true, 1, "LimitIt1");
                row(db, false, 2, "LimitIt2");
                row(db, false, 3, "LimitIt3");
                assertEquals(3, profiles().overLimit().get(OWNER).size());
                refused(() -> alt(4));
                profiles().revokeAlt(OWNER, uuid(3));
                profiles().reopen(OWNER, uuid(3), "LimitIt3", "synthetic-pass-3", true, "", "");
                assertEquals(3, names().size(), "原有角色停用后仍可重新开通");
            } finally {
                clean(db);
            }
        }
    }

    @Test
    void mainKeepsItsSlotWhenTwoAltsAlreadyExist() throws Exception {
        try (Connection db = new GameLoginLockDbIT().admin()) {
            clean(db);
            FREED.clear();
            try {
                row(db, false, 2, "LimitIt2");
                row(db, false, 3, "LimitIt3");
                refused(() -> profiles().create(OWNER, uuid(1), "LimitIt1", "synthetic-pass-1", false));
            } finally {
                clean(db);
            }
        }
    }

    /** 不经过插件里的进程内锁，直接并发写库。 */
    @Test
    void simultaneousAltsNeverExceedTheLimit() throws Exception {
        try (Connection db = new GameLoginLockDbIT().admin()) {
            FREED.clear();
            var pool = Executors.newFixedThreadPool(6);
            try {
                for (int round = 0; round < 8; round++) {
                    clean(db);
                    row(db, true, 1, "LimitIt1");
                    var go = new CountDownLatch(1);
                    List<Future<Boolean>> results = new ArrayList<>();
                    for (int index = 2; index < 8; index++) {
                        int mine = index;
                        results.add(pool.submit(() -> {
                            go.await();
                            try { alt(mine); return true; } catch (IllegalStateException expected) { return false; }
                        }));
                    }
                    go.countDown();
                    int opened = 0;
                    for (var result : results) if (result.get()) opened++;
                    assertTrue(opened <= 1, "round " + round + " opened " + opened);
                    assertEquals(1 + opened, names().size());
                }
            } finally {
                pool.shutdownNow();
                clean(db);
            }
        }
    }
}
