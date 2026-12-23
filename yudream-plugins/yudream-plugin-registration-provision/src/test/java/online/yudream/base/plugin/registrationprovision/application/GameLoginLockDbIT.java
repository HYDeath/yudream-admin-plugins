package online.yudream.base.plugin.registrationprovision.application;

import java.io.FileInputStream;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.*;
import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.registrationreview.api.RegistrationReviewApi;
import online.yudream.base.plugin.skin.api.PluginSkinProfile;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import online.yudream.base.plugin.registrationprovision.api.WebsitePrimaryAdmission.Decision;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 退群停用主号 / 小号与回归重新开通，对真实 MySQL 跑（只在显式给出 -Dyglogin.provision.config 与
 * -Dyglogin.it.admin 两个属性文件时运行；普通构建跳过）。库需与共享登录库同结构，网站账号只有列级 UPDATE。
 * 只写测试专用 UUID / owner，结束时清理。
 */
@EnabledIfSystemProperty(named = "yglogin.it.admin", matches = ".+")
class GameLoginLockDbIT {
    static final String OWNER = "899000000000000011";
    static final String MAIN = "a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7", ALT = "b8b8b8b8b8b8b8b8b8b8b8b8b8b8b8b8";
    static final String PREM = "c9c9c9c9c9c9c9c9c9c9c9c9c9c9c9c9";
    static final String OLD = "SHA256$abcdef$0000";

    final Map<String, Map<String, Object>> docs = new HashMap<>();
    @SuppressWarnings("unchecked")
    final PluginDocumentStore store = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginDocumentStore.class}, (p, m, a) -> switch (m.getName()) {
                case "save" -> { var copy = new LinkedHashMap<>((Map<String, Object>) a[2]); docs.put(a[0] + ":" + a[1], copy); yield copy; }
                case "findById" -> Optional.ofNullable(docs.get(a[0] + ":" + a[1])).map(LinkedHashMap::new);
                case "delete" -> { docs.remove(a[0] + ":" + a[1]); yield null; }
                default -> throw new UnsupportedOperationException(m.getName());
            });
    final Map<String, PluginSkinProfile> skins = new LinkedHashMap<>(Map.of(
            "itmain", new PluginSkinProfile(MAIN, "ItMain", OWNER, null, null, 0L),
            "italt", new PluginSkinProfile(ALT, "ItAlt", OWNER, null, null, 0L)));
    final online.yudream.base.plugin.accountidentity.application.IdentityService identities =
            new online.yudream.base.plugin.accountidentity.application.IdentityService(
                    new online.yudream.base.plugin.accountidentity.infrastructure.IdentityRepository(store));
    Optional<String> bound = Optional.empty();
    String skinPremium;
    final PluginSkinService skin = (PluginSkinService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginSkinService.class}, (p, m, a) -> switch (m.getName()) {
                case "officialBindOwner" -> bound;
                case "isOfficialProfile" -> false;
                case "premiumUuid" -> Optional.ofNullable(skinPremium);
                case "linkPremiumUuid" -> { skinPremium = (String) a[1]; yield null; }
                case "findProfileByName" -> Optional.ofNullable(skins.get(((String) a[0]).toLowerCase(Locale.ROOT)));
                case "findProfileByUuid" -> skins.values().stream().filter(profile -> profile.uuid().equals(a[0])).findFirst();
                default -> throw new UnsupportedOperationException(m.getName());
            });
    final RegistrationReviewApi review = userId -> Optional.of(new RegistrationReviewApi.Admission(userId, "approved", true, true, "triple", 1L));
    final PluginUserService users = (PluginUserService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginUserService.class}, (proxy, method, args) -> {
                if (!method.getName().equals("findById")) throw new UnsupportedOperationException(method.getName());
                return Optional.of(new PluginUserProfile((Long) args[0], "fixture", null, null, null, null, null, "ACTIVE"));
            });
    final FrameworkServices framework = (FrameworkServices) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{FrameworkServices.class}, (proxy, method, args) -> users);
    online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status member =
            online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status.IN_GROUP;
    final online.yudream.base.plugin.registrationprovision.api.QqGroupMembership membership = owner -> member;
    final PluginContext context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginContext.class}, (p, m, a) -> switch (m.getName()) {
                case "service" -> switch ((String) a[0]) {
                    case "registration-review" -> Optional.of(review);
                    case "yudream-skin" -> Optional.of(skin);
                    case "account-identity" -> Optional.of(identities);
                    // 与宿主一致：未声明依赖的插件直接拒绝（本插件不能声明 qqrobot，会成环）
                    case "qqrobot" -> throw new IllegalStateException("插件未声明依赖: qqrobot");
                    default -> Optional.empty();
                };
                case "services" -> List.of(membership);
                case "dependencyAvailable" -> true;
                case "framework" -> framework;
                default -> throw new UnsupportedOperationException(m.getName());
            });

    Connection admin() throws Exception {
        Properties a = new Properties();
        try (var in = new FileInputStream(System.getProperty("yglogin.it.admin"))) { a.load(in); }
        return DriverManager.getConnection(a.getProperty("url"), a.getProperty("user"), a.getProperty("password"));
    }

    static void exec(Connection db, String sql) throws Exception { try (var s = db.createStatement()) { s.executeUpdate(sql); } }
    static String q(Connection db, String sql) throws Exception {
        try (var s = db.createStatement(); var r = s.executeQuery(sql)) { return r.next() ? r.getString(1) : null; }
    }
    static void clean(Connection db) throws Exception {
        exec(db, "DELETE FROM user_profiles WHERE uniqueId IN ('" + MAIN + "','" + ALT + "')");
        exec(db, "DELETE FROM website_primary_profiles WHERE owner_id='" + OWNER + "'");
        exec(db, "DELETE FROM website_alt_profiles WHERE owner_id='" + OWNER + "'");
    }

    static List<String> brief(List<online.yudream.base.plugin.registrationprovision.api.WebsiteRoles.RoleLogin> roles) {
        return roles.stream().map(role -> role.name() + ":" + role.primary() + ":" + role.locked() + ":" + role.lockReason()).toList();
    }

    @Test
    void mistakenPremiumGoesBackToOfflineKeepingNameUuidAndPassword() throws Exception {
        try (Connection db = admin()) {
            clean(db);
            exec(db, "INSERT INTO website_primary_profiles VALUES ('" + OWNER + "','" + MAIN + "','ItMain')");
            exec(db, "INSERT INTO user_profiles(uniqueId,premiumId,lastNickname,hashedPassword) VALUES ('" + MAIN + "','" + PREM + "','ItMain','" + OLD + "')");
            String premium = "SELECT premiumId FROM user_profiles WHERE uniqueId='" + MAIN + "'";
            try {
                var repository = new ProvisionRepository(store);
                repository.save(OWNER, new LinkedHashMap<>(Map.of("id", OWNER, "userId", OWNER, "status", "PROVISIONED",
                        "profileUuid", MAIN, "profileName", "ItMain", "gameLoginReady", true, "premiumUuid", PREM)));
                var service = new ProvisionService(context, repository, new ProvisionSettings(store), name -> false, name -> Optional.empty());
                skinPremium = PREM;
                identities.upsertOfficial(OWNER, PREM, "ItMain", "it");
                assertThrows(IllegalArgumentException.class, () -> service.revertPremium(OWNER, "ItMain", "itmain"));
                assertThrows(IllegalStateException.class, () -> service.revertPremium("899000000000000012", "ItMain", "ItMain"), "别人的角色");
                bound = Optional.of(OWNER);
                assertTrue(assertThrows(IllegalStateException.class, () -> service.revertPremium(OWNER, "ItMain", "ItMain")).getMessage().contains("微软"));
                bound = Optional.empty();
                exec(db, "UPDATE user_profiles SET lastSeen=NOW() WHERE uniqueId='" + MAIN + "'");
                assertTrue(assertThrows(IllegalStateException.class, () -> service.revertPremium(OWNER, "ItMain", "ItMain")).getMessage().contains("进过服"));
                exec(db, "UPDATE user_profiles SET lastSeen=NULL WHERE uniqueId='" + MAIN + "'");
                assertEquals(PREM, q(db, premium), "被拒时不改动");

                service.revertPremium(OWNER, "ItMain", "ItMain");
                assertNull(q(db, premium));
                assertEquals("ItMain", q(db, "SELECT lastNickname FROM user_profiles WHERE uniqueId='" + MAIN + "'"));
                assertEquals(OLD, q(db, "SELECT hashedPassword FROM user_profiles WHERE uniqueId='" + MAIN + "'"));
                assertNull(repository.find(OWNER).orElseThrow().get("premiumUuid"));
                assertEquals(PREM, repository.find(OWNER).orElseThrow().get("premiumRevertedFrom"));
                assertEquals(MAIN, repository.find(OWNER).orElseThrow().get("profileUuid"));
                assertNull(skinPremium);
                assertTrue(identities.resolveOfficial(PREM).isEmpty(), "正版身份关联已释放");
                assertThrows(IllegalStateException.class, () -> service.revertPremium(OWNER, "ItMain", "ItMain"), "已是离线");
            } finally { clean(db); }
        }
    }

    @Test
    void groupLeaveLocksMainAndAltAndReturnRestoresLinks() throws Exception {
        try (Connection db = admin()) {
            clean(db);
            exec(db, "INSERT INTO website_primary_profiles VALUES ('" + OWNER + "','" + MAIN + "','ItMain')");
            exec(db, "INSERT INTO user_profiles(uniqueId,premiumId,lastNickname,hashedPassword) VALUES ('" + MAIN + "','" + PREM + "','ItMain','" + OLD + "')");
            exec(db, "INSERT INTO website_alt_profiles VALUES ('" + OWNER + "','" + ALT + "','ItAlt')");
            exec(db, "INSERT INTO user_profiles(uniqueId,premiumId,skinId,lastNickname,hashedPassword) VALUES ('" + ALT + "',NULL,'" + ALT + "','ItAlt','" + OLD + "')");
            try {
                var repository = new ProvisionRepository(store);
                repository.save(OWNER, new LinkedHashMap<>(Map.of("id", OWNER, "userId", OWNER, "status", "PROVISIONED",
                        "profileUuid", MAIN, "profileName", "ItMain", "gameLoginReady", true, "premiumUuid", PREM)));
                var settings = new ProvisionSettings(store);
                settings.update(Map.of("serverAddress", "play.example.test"));
                var service = new ProvisionService(context, repository, settings, name -> false, name -> Optional.empty());
                assertEquals(Decision.APPROVED, service.decision("ItMain", MAIN));
                assertEquals("play.example.test", service.status(OWNER).get("serverAddress"));

                // 退群按官网账号列出全部角色（主号在前），不依赖 QQ 绑定记录
                assertEquals(List.of("ItMain:true:false:", "ItAlt:false:false:"), brief(service.roleLogins(OWNER)));
                assertEquals(List.of(), service.roleLogins("899000000000000012"));
                assertEquals(OWNER, service.roleLogin(MAIN).orElseThrow().owner());
                assertTrue(service.roleLogin(PREM).isEmpty());

                // 退群：主号与小号一并停用
                service.revokeGameLogin(null, MAIN);
                service.revokeGameLogin(null, ALT);
                service.revokeGameLogin(null, MAIN); // 幂等

                assertEquals(List.of("ItMain:true:true:qq-group-leave", "ItAlt:false:true:qq-group-leave"),
                        brief(service.roleLogins(OWNER)), "停用后仍列出，带停用原因与原角色名");
                assertNull(q(db, "SELECT premiumId FROM user_profiles WHERE uniqueId='" + MAIN + "'"));
                assertNotEquals(OLD, q(db, "SELECT hashedPassword FROM user_profiles WHERE uniqueId='" + MAIN + "'"));
                assertNotNull(q(db, "SELECT hashedPassword FROM user_profiles WHERE uniqueId='" + MAIN + "'"));
                assertTrue(q(db, "SELECT player_name FROM website_primary_profiles WHERE profile_uuid='" + MAIN + "'").startsWith("!"));
                assertEquals("ItMain", q(db, "SELECT lastNickname FROM user_profiles WHERE uniqueId='" + MAIN + "'"), "角色名保留");
                assertNull(q(db, "SELECT skinId FROM user_profiles WHERE uniqueId='" + ALT + "'"));
                assertEquals(PREM, repository.findLock(MAIN).orElseThrow().get("premiumId"), "停用前正版关联已保存");
                assertEquals(ALT, repository.findLock(ALT).orElseThrow().get("skinId"), "停用前皮肤库关联已保存");

                assertEquals(Decision.DENIED, service.decision("ItMain", MAIN), "停用期间准入拒绝（不是 UNKNOWN 老玩家）");
                var status = service.status(OWNER);
                assertNull(status.get("serverAddress"), "停用期间不返回进服地址");
                assertEquals(Boolean.TRUE, status.get("gameLoginLocked"));
                assertEquals(Boolean.FALSE, status.get("admissionAllowed"));
                assertEquals("", service.primaryName(OWNER));
                assertTrue(new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles().nameHolder("ItMain").isPresent(),
                        "停用期间他人不能占用角色名");

                assertEquals(List.of("ItAlt"), status.get("lockedAlts"), "已停用小号列入 lockedAlts");

                // 未回群 / 无法确认：拒绝重新开通（主号与小号）
                member = online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status.NOT_IN_GROUP;
                var notBack = assertThrows(IllegalStateException.class, () -> service.completePrimary(OWNER, "ItMain", "fresh-pass-123", ""));
                assertTrue(notBack.getMessage().contains("还未重新加入 QQ 群"), notBack.getMessage());
                var altNotBack = assertThrows(IllegalStateException.class, () -> service.ensureAlt(OWNER, "ItAlt", "alt-pass-1234"));
                assertTrue(altNotBack.getMessage().contains("还未重新加入 QQ 群"), altNotBack.getMessage());
                member = online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status.UNKNOWN;
                var unsure = assertThrows(IllegalStateException.class, () -> service.completePrimary(OWNER, "ItMain", "fresh-pass-123", ""));
                assertTrue(unsure.getMessage().contains("暂时无法确认"), unsure.getMessage());
                assertTrue(q(db, "SELECT player_name FROM website_primary_profiles WHERE profile_uuid='" + MAIN + "'").startsWith("!"), "被拒时保持停用");
                member = online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status.IN_GROUP;

                // 回归：同名 + 新进服密码重新开通，正版关联按快照恢复
                assertThrows(IllegalStateException.class, () -> service.completePrimary(OWNER, "OtherName", "fresh-pass-123", ""));
                assertThrows(IllegalStateException.class, () -> service.completePrimary(OWNER, "ItMain", "fresh-pass-123", "d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0"));
                var reopened = service.completePrimary(OWNER, "ItMain", "fresh-pass-123", "");
                assertEquals(Boolean.TRUE, reopened.get("gameLoginReady"));
                assertNull(reopened.get("gameLoginLocked"));
                assertEquals(PREM, q(db, "SELECT premiumId FROM user_profiles WHERE uniqueId='" + MAIN + "'"), "正版关联恢复");
                assertEquals("ItMain", q(db, "SELECT player_name FROM website_primary_profiles WHERE profile_uuid='" + MAIN + "'"));
                assertTrue(repository.findLock(MAIN).isEmpty());
                assertEquals(OWNER, identities.resolveOfficial(PREM).orElseThrow().userId(), "重新开通时补登记正版身份");
                assertEquals(Decision.APPROVED, service.decision("ItMain", MAIN));
                assertEquals("play.example.test", service.status(OWNER).get("serverAddress"));

                // 小号回归：设置新密码重新开通，皮肤库关联恢复
                assertThrows(IllegalArgumentException.class, () -> service.ensureAlt(OWNER, "ItAlt", null));
                service.ensureAlt(OWNER, "ItAlt", "alt-pass-1234");
                assertEquals(ALT, q(db, "SELECT skinId FROM user_profiles WHERE uniqueId='" + ALT + "'"), "皮肤库关联恢复");
                assertEquals("ItAlt", q(db, "SELECT player_name FROM website_alt_profiles WHERE profile_uuid='" + ALT + "'"));
                assertTrue(repository.findLock(ALT).isEmpty());
                assertEquals(List.of(), service.status(OWNER).get("lockedAlts"));
            } finally {
                clean(db);
            }
        }
    }
}
