package online.yudream.base.plugin.registrationprovision.application;

import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.skin.api.PluginOfficialProfileSync.OfficialProfileChange;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 正版改名 → YGLogin 共享登录库（合成内存登录库，规则与 YgLoginProfiles 的 SQL 一致；不连接真实数据库）。
 * 名称守卫沿用 BUG-011/012：新名称已是他人游戏档案或官网映射时只报告冲突，不覆盖。
 */
class OfficialProfileLoginSyncTest {
    static final String OWNER = "1001";
    static final String OFFICIAL = "0123456789abcdef0123456789abcdef";

    /** 内存登录库：uniqueId → {premiumId, lastNickname}，映射 profile_uuid → {owner, player_name}。 */
    static final class FakeLogins implements OfficialProfileLoginSync.LoginStore {
        boolean configured = true;
        final Map<String, String[]> profiles = new LinkedHashMap<>();
        final Map<String, String[]> mappings = new LinkedHashMap<>();

        @Override public boolean configured() { return configured; }
        final java.util.List<String> releases = new java.util.ArrayList<>();
        RuntimeException releaseFailure;
        String bindConflictOwner;

        @Override
        public Optional<String> officialBindConflict(String owner, String uuid, String name) {
            bindConflictOwner = owner;
            return officialNameConflict(uuid, name);
        }

        @Override
        public online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.Release releaseOfficial(String owner, String uuid) {
            if (releaseFailure != null) throw releaseFailure;
            releases.add(owner + ":" + uuid);
            return online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.Release.DISABLED;
        }

        @Override
        public Optional<String> officialNameConflict(String uuid, String name) {
            for (var entry : profiles.entrySet()) {
                boolean sameName = name.equalsIgnoreCase(entry.getValue()[1]);
                if (sameName && !uuid.equals(entry.getKey()) && !uuid.equals(entry.getValue()[0])) {
                    return Optional.of("正版新角色名「" + name + "」已被其他玩家的游戏档案占用，暂不同步改名，请联系管理员处理");
                }
            }
            for (var entry : mappings.entrySet()) {
                if (name.equalsIgnoreCase(entry.getValue()[1]) && !uuid.equals(entry.getKey())) {
                    return Optional.of("正版新角色名「" + name + "」已被其他官网角色占用，暂不同步改名，请联系管理员处理");
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<String> syncOfficial(String owner, String uuid, String name) {
            String[] mapping = mappings.get(uuid);
            if (mapping == null) return Optional.empty();
            if (!owner.equals(mapping[0])) throw new IllegalStateException("游戏档案归属与正版绑定不一致，请联系管理员");
            String[] profile = profiles.get(uuid);
            if (profile[0] != null && !uuid.equals(profile[0])) throw new IllegalStateException("游戏档案已关联其他正版账号，请联系管理员");
            if (uuid.equals(profile[0]) && name.equals(profile[1]) && name.equals(mapping[1])) return Optional.of(uuid);
            Optional<String> conflict = officialNameConflict(uuid, name);
            if (conflict.isPresent()) throw new IllegalStateException(conflict.get());
            profile[0] = uuid;
            profile[1] = name;
            mapping[1] = name;
            return Optional.of(uuid);
        }
    }

    final Map<String, Map<String, Object>> docs = new HashMap<>();
    @SuppressWarnings("unchecked")
    final PluginDocumentStore store = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginDocumentStore.class}, (p, m, a) -> switch (m.getName()) {
                case "save" -> { var copy = new LinkedHashMap<>((Map<String, Object>) a[2]); docs.put(a[0] + ":" + a[1], copy); yield copy; }
                case "findById" -> Optional.ofNullable(docs.get(a[0] + ":" + a[1])).map(LinkedHashMap::new);
                default -> throw new UnsupportedOperationException(m.getName());
            });
    final FakeLogins logins = new FakeLogins();
    final OfficialProfileLoginSync sync = new OfficialProfileLoginSync(logins, new ProvisionRepository(store));

    void provisionedOfficialAlt(String name, String premium) {
        logins.profiles.put(OFFICIAL, new String[]{premium, name});
        logins.mappings.put(OFFICIAL, new String[]{OWNER, name});
    }

    @Test void firstSyncWritesPremiumIdAndKeepsUniqueId() {
        provisionedOfficialAlt("Notch", null);
        sync.apply(new OfficialProfileChange(OWNER, OFFICIAL, null, "Notch"));
        assertEquals(OFFICIAL, logins.profiles.get(OFFICIAL)[0], "premiumId = 官方 UUID");
        assertTrue(logins.profiles.containsKey(OFFICIAL), "uniqueId（进服 UUID）不变");
    }

    @Test void renamePropagatesToProfileAndMappingWithSameUuid() {
        provisionedOfficialAlt("OldName", OFFICIAL);
        var change = new OfficialProfileChange(OWNER, OFFICIAL, "OldName", "NewName");
        assertTrue(sync.renameConflict(change).isEmpty());
        sync.apply(change);
        assertEquals("NewName", logins.profiles.get(OFFICIAL)[1]);
        assertEquals("NewName", logins.mappings.get(OFFICIAL)[1]);
        assertEquals(1, logins.profiles.size(), "不新建档案");
        assertEquals(OFFICIAL, logins.profiles.get(OFFICIAL)[0]);
        // 重复投递幂等
        sync.apply(change);
        assertEquals("NewName", logins.profiles.get(OFFICIAL)[1]);
    }

    @Test void newNameTakenByOfflineOldPlayerIsReportedNotOverwritten() {
        provisionedOfficialAlt("OldName", OFFICIAL);
        logins.profiles.put("ffffffffffffffffffffffffffffffff", new String[]{null, "S1OldPlayer"});
        var change = new OfficialProfileChange(OWNER, OFFICIAL, "OldName", "s1oldplayer");
        String reason = sync.renameConflict(change).orElseThrow();
        assertTrue(reason.contains("已被其他玩家的游戏档案占用"), reason);
        assertEquals("OldName", logins.profiles.get(OFFICIAL)[1]);
        assertEquals("S1OldPlayer", logins.profiles.get("ffffffffffffffffffffffffffffffff")[1]);
        // apply 内部再核对一次（并发场景），冲突时抛出且不写入
        assertThrows(IllegalStateException.class, () -> sync.apply(change));
        assertEquals("OldName", logins.mappings.get(OFFICIAL)[1]);
    }

    @Test void newNameTakenByAnotherSiteRoleIsReported() {
        provisionedOfficialAlt("OldName", OFFICIAL);
        logins.mappings.put("eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee", new String[]{"2002", "Taken"});
        assertTrue(sync.renameConflict(new OfficialProfileChange(OWNER, OFFICIAL, "OldName", "Taken"))
                .orElseThrow().contains("已被其他官网角色占用"));
    }

    @Test void legacyPremiumProfileOfSamePlayerIsNotAConflict() {
        // YGLogin 早期以正版身份建档：uniqueId 为离线 UUID、premiumId = 本官方 UUID —— 同一玩家，不算冲突
        logins.profiles.put("dddddddddddddddddddddddddddddddd", new String[]{OFFICIAL, "Notch"});
        assertTrue(sync.renameConflict(new OfficialProfileChange(OWNER, OFFICIAL, null, "Notch")).isEmpty());
    }

    @Test void premiumIdOwnedByOtherAccountFailsClosed() {
        provisionedOfficialAlt("OldName", "99999999999999999999999999999999");
        assertThrows(IllegalStateException.class,
                () -> sync.apply(new OfficialProfileChange(OWNER, OFFICIAL, "OldName", "OldName")));
        assertEquals("99999999999999999999999999999999", logins.profiles.get(OFFICIAL)[0]);
    }

    @Test void notProvisionedCharacterIsLeftAlone() {
        sync.apply(new OfficialProfileChange(OWNER, OFFICIAL, "OldName", "NewName"));
        assertTrue(logins.profiles.isEmpty());
    }

    @Test void primaryRecordNameFollowsRenameSoAdmissionStillMatches() {
        provisionedOfficialAlt("OldName", OFFICIAL);
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("id", OWNER);
        record.put("profileUuid", OFFICIAL);
        record.put("profileName", "OldName");
        record.put("gameLoginReady", true);
        new ProvisionRepository(store).save(OWNER, record);
        sync.apply(new OfficialProfileChange(OWNER, OFFICIAL, "OldName", "NewName"));
        assertEquals("NewName", new ProvisionRepository(store).find(OWNER).orElseThrow().get("profileName"));
        assertEquals(OFFICIAL, new ProvisionRepository(store).find(OWNER).orElseThrow().get("profileUuid"));
    }

    @Test void unconfiguredLoginDatabaseSkipsWithoutError() {
        logins.configured = false;
        provisionedOfficialAlt("OldName", null);
        logins.profiles.put("ffffffffffffffffffffffffffffffff", new String[]{null, "NewName"});
        var change = new OfficialProfileChange(OWNER, OFFICIAL, "OldName", "NewName");
        assertTrue(sync.renameConflict(change).isEmpty());
        sync.apply(change);
        assertNull(logins.profiles.get(OFFICIAL)[0]);
        assertEquals("OldName", logins.profiles.get(OFFICIAL)[1]);
    }

    @Test void caseOnlyRenameIsPropagated() {
        provisionedOfficialAlt("notch", OFFICIAL);
        sync.apply(new OfficialProfileChange(OWNER, OFFICIAL, "notch", "Notch"));
        assertEquals("Notch", logins.profiles.get(OFFICIAL)[1]);
        assertEquals("Notch", logins.mappings.get(OFFICIAL)[1]);
    }

    @Test
    void releasedClearsTheGameLoginAndPropagatesFailures() {
        sync.released(OWNER, OFFICIAL);
        assertEquals(java.util.List.of(OWNER + ":" + OFFICIAL), logins.releases);
        logins.releaseFailure = new IllegalStateException("游戏档案正版信息清除失败，请稍后重试或联系管理员");
        assertThrows(IllegalStateException.class, () -> sync.released(OWNER, OFFICIAL),
                "失败必须抛给 yudream-skin，由其拒绝解绑");
    }

    @Test
    void releasedIsANoOpWithoutLoginDatabase() {
        logins.configured = false;
        logins.releaseFailure = new IllegalStateException("must not be called");
        sync.released(OWNER, OFFICIAL);
        assertTrue(logins.releases.isEmpty());
        assertTrue(sync.linkedRoleUuid(OWNER, OFFICIAL).isEmpty());
        assertTrue(!sync.canAttach(OWNER, OFFICIAL, OFFICIAL));
    }

    @Test
    void bindConflictCheckKnowsTheOwner() {
        sync.renameConflict(new OfficialProfileChange(OWNER, OFFICIAL, null, "Notch"));
        assertEquals(OWNER, logins.bindConflictOwner);
    }
}
