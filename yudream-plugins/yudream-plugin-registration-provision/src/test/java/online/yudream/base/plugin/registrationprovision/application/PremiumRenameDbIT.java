package online.yudream.base.plugin.registrationprovision.application;

import java.io.FileInputStream;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.*;
import online.yudream.base.plugin.registrationprovision.infrastructure.OfficialNames;
import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles;
import online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles.GameRole;
import online.yudream.base.plugin.registrationreview.api.RegistrationReviewApi;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 正版改名同步，对真实 MySQL 跑（开启条件与 {@link GameLoginLockDbIT} 相同）。
 * Mojang 与皮肤站用内存替身；登录代理进服改名用直接 UPDATE lastNickname 模拟。只写测试专用 UUID / owner，前后清理。
 */
@EnabledIfSystemProperty(named = "yglogin.it.admin", matches = ".+")
class PremiumRenameDbIT {
    static final String A = "899000000000000031", B = "899000000000000032", OTHER = "899000000000000033";
    // 开头各不相同：互换时的临时映射名取 UUID 前 15 位
    static final String UA = "1ae1a0e1a0e1a0e1a0e1a0e1a0e1a001", UB = "2be1a0e1a0e1a0e1a0e1a0e1a0e1a002",
            UALT = "3ce1a0e1a0e1a0e1a0e1a0e1a0e1a003", OFF = "4de1a0e1a0e1a0e1a0e1a0e1a0e1a004";
    static final String PA = "5ef2b0f2b0f2b0f2b0f2b0f2b0f2b001", PB = "6ff2b0f2b0f2b0f2b0f2b0f2b0f2b002",
            PALT = "7af2b0f2b0f2b0f2b0f2b0f2b0f2b003";
    static final String HASH = "SHA256$abcdef$0000";
    static final long MINUTE = 60_000L;

    /** 内存版 Mojang：names 是真实当前名；cached 模拟按 UUID 查到的旧缓存。 */
    static final class Mojang extends OfficialNames {
        final Map<String, String> names = new LinkedHashMap<>();
        final Map<String, String> cached = new HashMap<>();
        boolean down;

        @Override
        public Optional<String> nameOf(String uuid) {
            if (down) throw new IllegalStateException("测试：Mojang 不可用");
            return Optional.ofNullable(cached.getOrDefault(uuid, names.get(uuid)));
        }

        @Override
        public Map<String, Owner> ownersOf(Collection<String> wanted) {
            if (down) throw new IllegalStateException("测试：Mojang 不可用");
            assertTrue(wanted.size() <= BATCH);
            Map<String, Owner> owners = new HashMap<>();
            names.forEach((uuid, name) -> wanted.stream().filter(name::equalsIgnoreCase)
                    .forEach(hit -> owners.put(name.toLowerCase(Locale.ROOT), new Owner(uuid, name))));
            return owners;
        }
    }

    final Mojang mojang = new Mojang();
    final long[] now = {1_000_000_000L};
    final Map<String, Map<String, Object>> docs = new LinkedHashMap<>();
    @SuppressWarnings("unchecked")
    final PluginDocumentStore store = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginDocumentStore.class}, (p, m, a) -> switch (m.getName()) {
                case "save" -> { var copy = new LinkedHashMap<>((Map<String, Object>) a[2]); docs.put(a[0] + ":" + a[1], copy); yield copy; }
                case "findById" -> Optional.ofNullable(docs.get(a[0] + ":" + a[1])).map(LinkedHashMap::new);
                case "delete" -> { docs.remove(a[0] + ":" + a[1]); yield null; }
                case "findAll" -> docs.entrySet().stream().filter(e -> e.getKey().startsWith(a[0] + ":")).map(Map.Entry::getValue).toList();
                default -> throw new UnsupportedOperationException(m.getName());
            });

    /** 皮肤站角色名（角色 UUID → 名字）。 */
    final Map<String, String> skins = new LinkedHashMap<>();
    @SuppressWarnings("unchecked")
    final PluginSkinService skin = (PluginSkinService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginSkinService.class}, (p, m, a) -> switch (m.getName()) {
                case "followOfficialNames" -> followSkins((Map<String, String>) a[0]);
                case "findProfileByUuid" -> skinRoles().filter(role -> role.uuid().equals(a[0])).findFirst();
                case "findProfileByName" -> skinRoles().filter(role -> role.name().equalsIgnoreCase((String) a[0])).findFirst();
                case "isOfficialProfile" -> false;
                default -> throw new UnsupportedOperationException(m.getName());
            });

    java.util.stream.Stream<online.yudream.base.plugin.skin.api.PluginSkinProfile> skinRoles() {
        return skins.entrySet().stream().map(e -> new online.yudream.base.plugin.skin.api.PluginSkinProfile(e.getKey(), e.getValue(),
                List.of(UA, UALT).contains(e.getKey()) ? A : List.of(UB, PB).contains(e.getKey()) ? B : OTHER, null, null, 0L));
    }

    /** 新名是别的角色的就不改；同一批里互相让名可以一次改完。 */
    Set<String> followSkins(Map<String, String> names) {
        Map<String, String> moving = new LinkedHashMap<>();
        names.forEach((uuid, name) -> { if (skins.containsKey(uuid) && !name.equals(skins.get(uuid))) moving.put(uuid, name); });
        Set<String> blocked = new LinkedHashSet<>();
        boolean settled;
        do {
            settled = true;
            for (var entry : List.copyOf(moving.entrySet())) {
                boolean taken = skins.entrySet().stream().anyMatch(other -> !other.getKey().equals(entry.getKey())
                        && other.getValue().equalsIgnoreCase(entry.getValue())
                        && (!moving.containsKey(other.getKey()) || moving.get(other.getKey()).equalsIgnoreCase(entry.getValue())));
                if (taken) { moving.remove(entry.getKey()); blocked.add(entry.getKey()); settled = false; }
            }
        } while (!settled);
        skins.putAll(moving);
        return blocked;
    }

    final online.yudream.base.plugin.accountidentity.application.IdentityService identities =
            new online.yudream.base.plugin.accountidentity.application.IdentityService(
                    new online.yudream.base.plugin.accountidentity.infrastructure.IdentityRepository(store));
    final RegistrationReviewApi review = userId -> Optional.of(new RegistrationReviewApi.Admission(userId, "approved", true, true, "triple", 1L));
    final PluginUserService users = (PluginUserService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginUserService.class}, (proxy, method, args) -> {
                if (!method.getName().equals("findById")) throw new UnsupportedOperationException(method.getName());
                return Optional.of(new PluginUserProfile((Long) args[0], "fixture", null, null, null, null, null, "ACTIVE"));
            });
    final FrameworkServices framework = (FrameworkServices) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{FrameworkServices.class}, (proxy, method, args) -> users);
    /** QQ 侧绑定（UUID 或 name:… → 角色名）。 */
    final Map<String, String> bound = new LinkedHashMap<>();
    final online.yudream.base.plugin.registrationprovision.api.QqGroupMembership membership =
            new online.yudream.base.plugin.registrationprovision.api.QqGroupMembership() {
                @Override public Status status(String owner) { return Status.IN_GROUP; }
                @Override public Map<String, String> boundRoles(String owner) { return bound; }
            };
    final PluginContext context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginContext.class}, (p, m, a) -> switch (m.getName()) {
                case "service" -> switch ((String) a[0]) {
                    case "registration-review" -> Optional.of(review);
                    case "yudream-skin" -> Optional.of(skin);
                    case "account-identity" -> Optional.of(identities);
                    default -> Optional.empty();
                };
                case "services" -> List.of(membership);
                case "dependencyAvailable" -> true;
                case "framework" -> framework;
                default -> throw new UnsupportedOperationException(m.getName());
            });

    final ProvisionRepository repository = new ProvisionRepository(store);
    final YgLoginProfiles profiles = new YgLoginProfiles(repository::slotFreed);
    ProvisionService service;
    PremiumRenames renames;
    Connection db;

    @BeforeEach
    void setUp() throws Exception {
        Properties a = new Properties();
        try (var in = new FileInputStream(System.getProperty("yglogin.it.admin"))) { a.load(in); }
        db = DriverManager.getConnection(a.getProperty("url"), a.getProperty("user"), a.getProperty("password"));
        clean();
        service = new ProvisionService(context, repository, new ProvisionSettings(store), name -> false, name -> Optional.empty());
        renames = new PremiumRenames(context, repository, profiles, mojang, service::followPrimaryName, Runnable::run, () -> now[0]);
        renames.paceMillis = renames.backoffMillis = 0;
        service.attachRenames(renames);
    }

    @AfterEach
    void tearDown() throws Exception {
        try { clean(); } finally { db.close(); }
    }

    void clean() throws Exception {
        exec("DELETE FROM user_profiles WHERE uniqueId IN ('" + String.join("','", UA, UB, UALT, OFF, PA, PB, PALT) + "')");
        for (String table : List.of("website_primary_profiles", "website_alt_profiles")) {
            exec("DELETE FROM " + table + " WHERE owner_id IN ('" + String.join("','", A, B, OTHER) + "')");
        }
    }

    void exec(String sql) throws Exception { try (var s = db.createStatement()) { s.executeUpdate(sql); } }

    String q(String sql) throws Exception {
        try (var s = db.createStatement(); var r = s.executeQuery(sql)) { return r.next() ? r.getString(1) : null; }
    }

    /** 开通一个正版角色：登录库、官网映射、开通记录（主号）、皮肤站、正版身份、Mojang 全部用同一个名字。 */
    void premium(String owner, String uuid, String premiumId, String name, boolean primary) throws Exception {
        exec("INSERT INTO " + table(primary) + " VALUES ('" + owner + "','" + uuid + "','" + name + "')");
        exec("INSERT INTO user_profiles(uniqueId,premiumId,lastNickname,hashedPassword) VALUES ('"
                + uuid + "','" + premiumId + "','" + name + "','" + HASH + "')");
        if (primary) repository.save(owner, new LinkedHashMap<>(Map.of("id", owner, "userId", owner, "status", "PROVISIONED",
                "profileUuid", uuid, "profileName", name, "gameLoginReady", true, "premiumUuid", premiumId)));
        skins.put(uuid, name);
        identities.upsertOfficial(owner, premiumId, name, "it");
        mojang.names.put(premiumId, name);
    }

    static String table(boolean primary) { return primary ? "website_primary_profiles" : "website_alt_profiles"; }

    /** 玩家用新名进服：代理只改登录库。 */
    void proxyJoin(String uuid, String name) throws Exception {
        exec("UPDATE user_profiles SET lastNickname='" + name + "' WHERE uniqueId='" + uuid + "'");
    }

    String login(String uuid) throws Exception { return q("SELECT lastNickname FROM user_profiles WHERE uniqueId='" + uuid + "'"); }
    String premiumId(String uuid) throws Exception { return q("SELECT premiumId FROM user_profiles WHERE uniqueId='" + uuid + "'"); }
    String hash(String uuid) throws Exception { return q("SELECT hashedPassword FROM user_profiles WHERE uniqueId='" + uuid + "'"); }
    String mapped(String uuid) throws Exception {
        String main = q("SELECT player_name FROM website_primary_profiles WHERE profile_uuid='" + uuid + "'");
        return main != null ? main : q("SELECT player_name FROM website_alt_profiles WHERE profile_uuid='" + uuid + "'");
    }
    Object recordName(String owner) { return repository.find(owner).orElseThrow().get("profileName"); }
    String label(String premiumId) { return identities.resolveOfficial(premiumId).orElseThrow().label(); }

    /** 与 website-content 的 LotteryService 报名资格查询同样的连接条件。 */
    String lotteryName(String owner) throws Exception {
        return q("SELECT m.player_name FROM website_primary_profiles m JOIN user_profiles p"
                + " ON REPLACE(LOWER(p.uniqueId),'-','')=m.profile_uuid AND m.player_name=p.lastNickname WHERE m.owner_id='" + owner + "'");
    }

    List<String> roles(String owner) {
        return service.gameRoles(owner).stream().map(GameRole::name).toList();
    }

    /** 登录库、映射、皮肤站、身份显示名都是 name。 */
    void assertNamed(String uuid, String premiumId, String name) throws Exception {
        assertEquals(name, login(uuid), "登录库");
        assertEquals(name, mapped(uuid), "官网映射");
        assertEquals(name, skins.get(uuid), "皮肤站");
        assertEquals(name, label(premiumId), "身份显示名");
        assertEquals(premiumId, premiumId(uuid), "premiumId 不变");
    }

    @Test
    void ordinaryRenameWorksBeforeHealingAndEverythingFollowsAfter() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        assertEquals(List.of("ItRnOld"), roles(A)); // 用掉本人 10 分钟内的顺手核对
        mojang.names.put(PA, "ItRnNew");
        proxyJoin(UA, "ItRnNew");

        assertEquals(List.of("ItRnNew"), roles(A), "官网映射没跟上时角色仍是本人的");
        service.changeGamePassword(A, "ItRnNew", "", "new-pass-1234");
        String changed = hash(UA);
        assertNotEquals(HASH, changed);
        assertEquals("ItRnOld", mapped(UA), "此时还没有更正");
        assertNull(lotteryName(A), "更正前抽奖查不到");

        renames.healDrifted();
        assertNamed(UA, PA, "ItRnNew");
        assertEquals("ItRnNew", recordName(A));
        assertEquals("ItRnNew", lotteryName(A));
        assertEquals(UA, q("SELECT uniqueId FROM user_profiles WHERE lastNickname='ItRnNew'"));
        assertEquals(changed, hash(UA), "更正不动密码");
        assertTrue(service.renameNotices().isEmpty());
    }

    @Test
    void healingNeedsNoNotificationAndOpeningRolesAlsoChecks() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        mojang.names.put(PA, "ItRnNew");
        proxyJoin(UA, "ItRnNew");
        renames.healDrifted(); // 全程不调 refresh
        renames.healDrifted();
        assertNamed(UA, PA, "ItRnNew");
        assertEquals(HASH, hash(UA));

        mojang.names.put(PA, "ItRnNext");
        proxyJoin(UA, "ItRnNext");
        now[0] += 11 * MINUTE;
        roles(A); // 测试里后台执行器是同步的
        assertNamed(UA, PA, "ItRnNext");
        assertEquals("ItRnNext", recordName(A));
    }

    @Test
    void newNameHeldByOfflinePlayerIsNotStolen() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        exec("INSERT INTO user_profiles(uniqueId,premiumId,lastNickname,hashedPassword) VALUES ('" + OFF + "',NULL,'ItRnTaken','" + HASH + "')");
        mojang.names.put(PA, "ItRnTaken");

        renames.sweep();
        assertEquals("ItRnOld", login(UA));
        assertEquals("ItRnOld", mapped(UA));
        assertEquals("ItRnOld", skins.get(UA));
        assertEquals("ItRnOld", recordName(A));
        assertEquals("ItRnTaken", login(OFF));
        assertNull(premiumId(OFF));
        assertEquals(HASH, hash(OFF));
        var listed = service.gameRoles(A);
        assertEquals(List.of("ItRnOld"), listed.stream().map(GameRole::name).toList());
        assertNotNull(listed.get(0).notice());
        assertTrue(listed.get(0).notice().contains("ItRnTaken"), listed.get(0).notice());
        assertEquals(1, service.renameNotices().size());
        var refreshed = renames.refresh(PA).orElseThrow();
        assertEquals(Boolean.FALSE, refreshed.get("renamed"));
        assertNotNull(refreshed.get("conflict"));

        exec("DELETE FROM user_profiles WHERE uniqueId='" + OFF + "'");
        now[0] += 31 * MINUTE;
        renames.sweep();
        assertNull(service.gameRoles(A).get(0).notice(), "名字空出来后提示消失");
        assertTrue(service.renameNotices().isEmpty());
        assertEquals("ItRnOld", login(UA), "还没进服，先不改");

        proxyJoin(UA, "ItRnTaken");
        renames.healDrifted();
        assertNamed(UA, PA, "ItRnTaken");
    }

    @Test
    void primaryAndAltBothRenamed() throws Exception {
        premium(A, UA, PA, "ItRnMain", true);
        premium(A, UALT, PALT, "ItRnAlt", false);
        mojang.names.put(PA, "ItRnMain2");
        mojang.names.put(PALT, "ItRnAlt2");
        proxyJoin(UA, "ItRnMain2");
        proxyJoin(UALT, "ItRnAlt2");
        renames.healDrifted();
        assertNamed(UA, PA, "ItRnMain2");
        assertNamed(UALT, PALT, "ItRnAlt2");
        assertEquals("ItRnMain2", recordName(A), "开通记录只跟主号");
        assertEquals(List.of("ItRnMain2", "ItRnAlt2"), roles(A));
    }

    @Test
    void lockedAndReleasedRolesNeverComeBack() throws Exception {
        premium(A, UA, PA, "ItRnLocked", true);
        premium(B, PB, PB, "ItRnGone", true); // 官方角色档案（uniqueId = 官方 UUID），解除后映射名为 #…
        profiles.lockGameLogin(null, UA, true, snapshot -> { });
        profiles.releaseOfficial(B, PB);
        String lockedName = mapped(UA), releasedName = mapped(PB), lockedHash = hash(UA), releasedHash = hash(PB);
        assertTrue(lockedName.startsWith("!"), lockedName);
        assertTrue(releasedName.startsWith("#"), releasedName);
        assertNull(premiumId(UA));
        mojang.names.put(PA, "ItRnLocked2");
        mojang.names.put(PB, "ItRnGone2");

        renames.healDrifted();
        renames.sweep();
        assertTrue(renames.refresh(PA).isEmpty());
        assertTrue(renames.refresh(PB).isEmpty());
        assertEquals(List.of(), roles(A));
        assertEquals(List.of(), roles(B));
        assertEquals(lockedName, mapped(UA));
        assertEquals(releasedName, mapped(PB));
        assertEquals("ItRnLocked", login(UA));
        assertEquals("ItRnGone", login(PB));
        assertEquals(lockedHash, hash(UA));
        assertEquals(releasedHash, hash(PB));
        assertNull(premiumId(UA));
        assertEquals("ItRnLocked", recordName(A));
        assertThrows(IllegalArgumentException.class, () -> service.changeGamePassword(A, "ItRnLocked", "", "new-pass-1234"));
    }

    @Test
    void swappedNamesAreFixedBySweepBeforeAnyoneJoins() throws Exception {
        premium(A, UA, PA, "ItRnLeft", true);
        premium(B, UB, PB, "ItRnRight", true);
        mojang.names.put(PA, "ItRnRight");
        mojang.names.put(PB, "ItRnLeft");
        renames.sweep();
        assertNamed(UA, PA, "ItRnRight");
        assertNamed(UB, PB, "ItRnLeft");
        assertEquals("ItRnRight", recordName(A));
        assertEquals("ItRnLeft", recordName(B));
        assertEquals(HASH, hash(UA));
        assertEquals(HASH, hash(UB));
        assertTrue(service.renameNotices().isEmpty());
    }

    @Test
    void takingAGivenUpNameMovesBoth() throws Exception {
        premium(A, UA, PA, "ItRnFirst", true);
        premium(B, UB, PB, "ItRnSecond", true);
        mojang.names.put(PA, "ItRnThird");
        mojang.names.put(PB, "ItRnFirst");
        renames.sweep();
        assertNamed(UA, PA, "ItRnThird");
        assertNamed(UB, PB, "ItRnFirst");
        assertEquals("ItRnThird", recordName(A));
        assertEquals("ItRnFirst", recordName(B));
        assertTrue(service.renameNotices().isEmpty());
    }

    @Test
    void renamedAgainBeforeHealing() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        proxyJoin(UA, "ItRnOnce");
        mojang.names.put(PA, "ItRnTwice");
        renames.healDrifted();
        assertNamed(UA, PA, "ItRnTwice");
        assertEquals("ItRnTwice", recordName(A));
        assertEquals(HASH, hash(UA));
    }

    @Test
    void staleUuidLookupNeverRevertsTheLoginName() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        mojang.names.put(PA, "ItRnNew");
        mojang.cached.put(PA, "ItRnOld");
        proxyJoin(UA, "ItRnNew");
        renames.healDrifted();
        assertNamed(UA, PA, "ItRnNew");
        renames.sweep();
        assertEquals("ItRnNew", renames.refresh(PA).orElseThrow().get("name"));
        now[0] += 11 * MINUTE;
        roles(A);
        assertNamed(UA, PA, "ItRnNew");
        assertEquals("ItRnNew", recordName(A));
    }

    @Test
    void mojangOutageChangesNothingAndRetriesLater() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        mojang.names.put(PA, "ItRnNew");
        proxyJoin(UA, "ItRnNew");
        mojang.down = true;
        renames.healDrifted();
        renames.sweep();
        assertEquals("ItRnOld", mapped(UA));
        assertEquals("ItRnNew", login(UA));
        assertEquals("ItRnOld", skins.get(UA));
        assertEquals("ItRnOld", recordName(A));
        assertEquals("ItRnOld", label(PA));

        mojang.down = false;
        now[0] += MINUTE;
        renames.healDrifted();
        assertEquals("ItRnOld", mapped(UA), "5 分钟内不重试");
        now[0] += 5 * MINUTE;
        renames.healDrifted();
        assertNamed(UA, PA, "ItRnNew");
        assertEquals("ItRnNew", recordName(A));
    }

    @Test
    void otherOwnerCannotChangeThePassword() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        mojang.names.put(PA, "ItRnNew");
        proxyJoin(UA, "ItRnNew");
        for (int round = 0; round < 2; round++) { // 更正前后各一次
            for (String name : List.of("ItRnNew", "ItRnOld")) {
                assertThrows(IllegalArgumentException.class, () -> service.changeGamePassword(OTHER, name, "", "new-pass-1234"));
            }
            assertThrows(IllegalArgumentException.class, () -> service.changeGamePassword(A, "ItRnOld", "", "new-pass-1234"), "旧名不再可用");
            assertEquals(HASH, hash(UA));
            renames.healDrifted();
        }
    }

    @Test
    void refreshKnownUnknownAndLocked() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        premium(B, UB, PB, "ItRnLocked", true);
        profiles.lockGameLogin(null, UB, true, snapshot -> { });
        mojang.names.put(PA, "ItRnNew");
        mojang.names.put(PB, "ItRnLocked2");

        var body = renames.refresh(PA).orElseThrow(); // 还没进服也直接改
        assertEquals(PA, body.get("officialUuid"));
        assertEquals("ItRnNew", body.get("name"));
        assertEquals("ItRnNew", body.get("officialName"));
        assertEquals(Boolean.TRUE, body.get("renamed"));
        assertNull(body.get("conflict"));
        assertNamed(UA, PA, "ItRnNew");
        assertEquals("ItRnNew", recordName(A));
        assertEquals(Boolean.FALSE, renames.refresh(PA).orElseThrow().get("renamed"));

        assertTrue(renames.refresh("0123456789abcdef0123456789abcdef").isEmpty());
        assertTrue(renames.refresh(PB).isEmpty());
        assertEquals("ItRnLocked", login(UB));
        assertTrue(mapped(UB).startsWith("!"));
    }

    @Test
    void skinNameTakenKeepsSkinNameButGameNameFollows() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        skins.put(OFF, "ItRnNew"); // 只在皮肤站占用
        mojang.names.put(PA, "ItRnNew");
        proxyJoin(UA, "ItRnNew");
        renames.healDrifted();
        assertEquals("ItRnNew", mapped(UA));
        assertEquals("ItRnOld", skins.get(UA));
        assertEquals("ItRnNew", skins.get(OFF));
        assertNotNull(service.gameRoles(A).get(0).notice());
    }

    /** 改名进服后还没同步就退群停用，旧名随后归了别的正版玩家：回归时按停用时的新名开通，不与别人冲突。 */
    @Test
    void lockedBeforeSyncReopensUnderTheNewName() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        premium(A, UALT, PALT, "ItRnAltOld", false);
        proxyJoin(UA, "ItRnNew");
        proxyJoin(UALT, "ItRnAltNew");
        mojang.names.put(PA, "ItRnNew");
        mojang.names.put(PALT, "ItRnAltNew");
        service.revokeGameLogin(A, UA);
        service.revokeGameLogin(A, UALT);
        premium(B, UB, PB, "ItRnOld", true);
        skins.put(UB, "ItRnOther");
        assertEquals(List.of("ItRnAltNew"), profiles.lockedAlts(A).stream().map(YgLoginProfiles.LockedAlt::name).toList());

        service.completePrimary(A, "ItRnOld", "new-pass-1234", "");
        assertEquals("ItRnNew", login(UA));
        assertEquals("ItRnNew", mapped(UA));
        assertEquals("ItRnNew", recordName(A));
        assertEquals(PA, premiumId(UA));
        service.ensureAlt(A, "ItRnAltNew", "new-pass-5678");
        assertEquals("ItRnAltNew", login(UALT));
        assertEquals("ItRnAltNew", mapped(UALT));
        assertEquals(PALT, premiumId(UALT));
        assertEquals("ItRnOld", login(UB));
        assertEquals(PB, premiumId(UB));

        // 重新开通时已顺手核对，皮肤站和身份显示名不用等巡检
        assertNamed(UA, PA, "ItRnNew");
        assertNamed(UALT, PALT, "ItRnAltNew");
    }

    /** 停用快照丢失、或快照里没有名字：按原来的名字重新开通，不能写成别的名字。 */
    @Test
    void reopeningWithoutASnapshotNameKeepsTheKnownName() throws Exception {
        premium(A, UA, PA, "ItRnMain", true);
        premium(A, UALT, PALT, "ItRnAlt", false);
        service.revokeGameLogin(A, UA);
        service.revokeGameLogin(A, UALT);
        repository.deleteLock(UA);
        var lock = new LinkedHashMap<>(repository.findLock(UALT).orElseThrow());
        lock.remove("name");
        repository.saveLock(UALT, lock);
        service.completePrimary(A, "ItRnMain", "new-pass-1234", "");
        service.ensureAlt(A, "ItRnAlt", "new-pass-5678");
        assertEquals("ItRnMain", login(UA));
        assertEquals("ItRnMain", mapped(UA));
        assertEquals("ItRnMain", recordName(A));
        assertEquals("ItRnAlt", login(UALT));
        assertEquals("ItRnAlt", mapped(UALT));
    }

    /** 第一次开通小号：QQ 侧只按名字记过这个小号，不能重复算名额。 */
    @Test
    void firstAltAlreadyBoundByNameIsNotCountedTwice() throws Exception {
        premium(A, UA, PA, "ItRnMain", true);
        skins.put(UALT, "ItRnAlt");
        bound.put("name:itrnalt", "ItRnAlt");
        service.ensureAlt(A, "ItRnAlt", "new-pass-5678");
        assertEquals("ItRnAlt", login(UALT));
        assertEquals("ItRnAlt", mapped(UALT));
    }

    /** 皮肤站还是旧名时在群里绑定主号：主号已经开通，不当成小号再建一次。 */
    @Test
    void bindingTheMainRoleByItsOldSkinNameStillWorks() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        skins.put(OFF, "ItRnNew");
        mojang.names.put(PA, "ItRnNew");
        proxyJoin(UA, "ItRnNew");
        renames.healDrifted();
        assertEquals("ItRnOld", skins.get(UA));
        assertEquals("ItRnNew", recordName(A));
        service.ensureAlt(A, "ItRnOld", null);
        assertEquals("ItRnNew", login(UA));
        assertNull(q("SELECT 1 FROM website_alt_profiles WHERE owner_id='" + A + "'"));
    }

    /** 官方接口时好时坏：失败次数不累计，列表后面的角色也要查到。 */
    @Test
    void scatteredMojangFailuresDoNotStopTheSweep() throws Exception {
        premium(A, UA, PA, "ItRnLeft", true);
        premium(B, UB, PB, "ItRnRight", true);
        mojang.names.put(PA, "ItRnRight");
        mojang.names.put(PB, "ItRnLeft");
        var flaky = new YgLoginProfiles(repository::slotFreed) {
            @Override
            public List<PremiumRole> premiumRoles() {
                var all = new java.util.ArrayList<PremiumRole>();
                for (int i = 0; i < 50; i++) all.add(new PremiumRole(OTHER, "f".repeat(30) + "%02d".formatted(i), "e".repeat(30) + "%02d".formatted(i), "ItPad" + i, "ItPad" + i, false));
                all.addAll(super.premiumRoles());
                return all;
            }
        };
        int[] calls = {0};
        var unsteady = new OfficialNames() {
            @Override public Optional<String> nameOf(String uuid) { return mojang.nameOf(uuid); }
            @Override public Map<String, Owner> ownersOf(Collection<String> names) {
                // 第 1、3、5 批失败，其余成功
                if (names.size() > 1 && names.stream().anyMatch(name -> name.startsWith("ItPad")) && calls[0]++ % 2 == 0) throw new IllegalStateException("测试：429");
                return mojang.ownersOf(names);
            }
        };
        var sweeper = new PremiumRenames(context, repository, flaky, unsteady, service::followPrimaryName, Runnable::run, () -> now[0]);
        sweeper.paceMillis = sweeper.backoffMillis = 0;
        sweeper.sweep();
        assertTrue(calls[0] >= 5);
        assertNamed(UA, PA, "ItRnRight");
        assertNamed(UB, PB, "ItRnLeft");
    }

    @Test
    void unbindingWaitsUntilTheRenameIsSynced() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        proxyJoin(UA, "ItRnNew");
        mojang.names.put(PA, "ItRnNew");
        assertThrows(IllegalStateException.class, () -> profiles.releaseOfficial(A, PA));
        assertEquals(PA, premiumId(UA));
        renames.healDrifted();
        assertEquals(YgLoginProfiles.Release.PREMIUM_CLEARED, profiles.releaseOfficial(A, PA));
        assertEquals(List.of("ItRnNew"), roles(A));
    }

    /** 两个官方接口都还是旧缓存：不能把代理刚验证过的新名改回去。 */
    @Test
    void bothMojangAnswersStaleKeepTheJoinedName() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        proxyJoin(UA, "ItRnNew");
        renames.healDrifted();
        assertEquals("ItRnNew", login(UA));
        assertEquals("ItRnOld", mapped(UA));
        assertEquals(List.of("ItRnNew"), roles(A));
        mojang.names.put(PA, "ItRnNew");
        now[0] += 6 * MINUTE;
        renames.healDrifted();
        assertNamed(UA, PA, "ItRnNew");
    }

    /** 还没进服时由通知触发的主动改名：皮肤站里别人的同名角色还没开通，不能先占掉登录名。 */
    @Test
    void refreshDoesNotClaimANameUsedOnTheSkinSite() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        skins.put(OFF, "ItRnNew");
        mojang.names.put(PA, "ItRnNew");
        var body = renames.refresh(PA).orElseThrow();
        assertEquals(false, body.get("renamed"));
        assertNotNull(body.get("conflict"));
        assertNamed(UA, PA, "ItRnOld");
        assertEquals(1, service.renameNotices().size());
        // 登录名没被占，玩家自己用新名进服不受影响，下一次核对就不再提示
        assertNull(service.gameRoles(A).getFirst().notice());
        assertEquals(List.of("ItRnOld"), roles(A));
    }

    /** 退群停用与改名事务互相等待时，数据库让停用失败重来：必须自动重试，不能让已退群的角色还能进服。 */
    @Test
    void lockRetriesAfterDeadlock() throws Exception {
        premium(A, UA, PA, "ItRnOld", true);
        premium(B, UB, PB, "ItRnOther", true);
        db.setAutoCommit(false);
        try {
            // 多改几行，让数据库选停用那一方作为牺牲者
            for (int i = 0; i < 20; i++) exec("UPDATE user_profiles SET hashedPassword='SHA256$x$" + i + "' WHERE uniqueId IN ('" + UA + "','" + UB + "')");
            var attempts = new java.util.concurrent.atomic.AtomicInteger();
            var result = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                    profiles.lockGameLogin(null, UA, true, snapshot -> attempts.incrementAndGet()));
            Thread.sleep(700);
            q("SELECT player_name FROM website_primary_profiles WHERE profile_uuid='" + UA + "' FOR UPDATE");
            assertFalse(result.isDone());
            db.rollback();
            assertEquals(YgLoginProfiles.Revoke.REVOKED, result.get(10, java.util.concurrent.TimeUnit.SECONDS).result());
            assertEquals(1, attempts.get());
        } finally {
            db.rollback();
            db.setAutoCommit(true);
        }
        assertTrue(mapped(UA).startsWith("!"));
        assertNull(premiumId(UA));
    }
}
