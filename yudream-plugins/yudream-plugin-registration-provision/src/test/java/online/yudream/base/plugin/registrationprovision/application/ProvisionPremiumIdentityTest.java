package online.yudream.base.plugin.registrationprovision.application;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.Consumer;
import online.yudream.base.plugin.accountidentity.api.AccountIdentityApi;
import online.yudream.base.plugin.accountidentity.application.IdentityService;
import online.yudream.base.plugin.accountidentity.infrastructure.IdentityRepository;
import online.yudream.base.plugin.registrationprovision.api.QqGroupMembership;
import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles;
import online.yudream.base.plugin.registrationreview.api.RegistrationReviewApi;
import online.yudream.base.plugin.skin.api.PluginSkinProfile;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.skin.api.PluginSkinTexture;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 官网开通 / 重新开通 / 转回离线时的正版身份登记。身份服务用真实实现，共享登录库与皮肤站为内存替身。 */
class ProvisionPremiumIdentityTest {
    static final String OWNER = "1001", OTHER = "2002";
    static final String PREMIUM = "0123456789abcdef0123456789abcdef", STRANGER = "fedcba9876543210fedcba9876543210";

    final Map<String, Map<String, Object>> docs = new HashMap<>();
    @SuppressWarnings("unchecked")
    final PluginDocumentStore store = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginDocumentStore.class}, (p, m, a) -> switch (m.getName()) {
                case "save" -> { var copy = new LinkedHashMap<>((Map<String, Object>) a[2]); docs.put(a[0] + ":" + a[1], copy); yield copy; }
                case "findById" -> Optional.ofNullable(docs.get(a[0] + ":" + a[1])).map(LinkedHashMap::new);
                case "delete" -> { docs.remove(a[0] + ":" + a[1]); yield null; }
                default -> throw new UnsupportedOperationException(m.getName());
            });
    final IdentityService identities = new IdentityService(new IdentityRepository(store));
    Object identityService = identities;

    final Map<String, PluginSkinProfile> skins = new LinkedHashMap<>();
    final Map<String, String> skinPremium = new HashMap<>();
    final Set<String> officialRoles = new HashSet<>();
    final PluginSkinService skin = (PluginSkinService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginSkinService.class}, (p, m, a) -> switch (m.getName()) {
                case "findProfileByName" -> Optional.ofNullable(skins.get(((String) a[0]).toLowerCase(Locale.ROOT)));
                case "createPlayerForOwner" -> role((String) a[0], (String) a[1]);
                case "findProfileByUuid" -> skins.values().stream().filter(profile -> profile.uuid().equals(a[0])).findFirst();
                case "isOfficialProfile" -> officialRoles.contains(a[0]);
                case "officialBindOwner" -> Optional.empty();
                case "premiumUuid" -> Optional.ofNullable(skinPremium.get(a[0]));
                case "linkPremiumUuid" -> { if (a[1] == null) skinPremium.remove(a[0]); else skinPremium.put((String) a[0], (String) a[1]); yield null; }
                default -> throw new UnsupportedOperationException(m.getName());
            });

    PluginSkinProfile role(String owner, String name) {
        return role(owner, name, UUID.randomUUID().toString().replace("-", ""), null);
    }

    PluginSkinProfile role(String owner, String name, String uuid, PluginSkinTexture chosen) {
        var created = new PluginSkinProfile(uuid, name, owner, chosen, null, 0L);
        skins.put(name.toLowerCase(Locale.ROOT), created);
        return created;
    }

    final QqGroupMembership membership = new QqGroupMembership() {
        @Override public Status status(String owner) { return Status.IN_GROUP; }
        @Override public Link link(String owner) { return Link.LINKED; }
    };
    final RegistrationReviewApi review = userId -> Optional.of(new RegistrationReviewApi.Admission(userId, "approved", true, true, "triple", 1L));
    final PluginUserService users = (PluginUserService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginUserService.class}, (proxy, method, args) ->
                    Optional.of(new PluginUserProfile((Long) args[0], "fixture", null, null, null, null, null, "ACTIVE")));
    final FrameworkServices framework = (FrameworkServices) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{FrameworkServices.class}, (proxy, method, args) -> users);
    final PluginContext context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginContext.class}, (p, m, a) -> switch (m.getName()) {
                case "service" -> switch ((String) a[0]) {
                    case "registration-review" -> Optional.of(review);
                    case "yudream-skin" -> Optional.of(skin);
                    case "account-identity" -> Optional.ofNullable(identityService);
                    default -> Optional.empty();
                };
                case "services" -> List.of(membership);
                case "dependencyAvailable" -> !"account-identity".equals(a[0]) || identityService != null;
                case "framework" -> framework;
                default -> throw new UnsupportedOperationException(m.getName());
            });

    /** 共享登录库：游戏档案 UUID → premiumId（离线为空串）。 */
    final Map<String, String> game = new HashMap<>();
    final YgLoginProfiles profiles = new YgLoginProfiles() {
        @Override public boolean configured() { return true; }
        @Override public boolean premiumTaken(String premiumId) { return game.containsValue(premiumId); }
        @Override public List<RoleMapping> occupying(String owner) { return List.of(); }
        @Override public List<LockedAlt> lockedAlts(String owner) { return List.of(); }
        @Override public void create(String owner, String uuid, String name, String password, boolean premium) {
            game.putIfAbsent(uuid, premium ? uuid : "");
        }
        @Override public void createWithPremium(String owner, String uuid, String name, String password, String premiumId) {
            game.putIfAbsent(uuid, premiumId); // 与真实实现一致：已存在的档案不改 premiumId
        }
        @Override public void reopen(String owner, String uuid, String name, String password, boolean alt, String premium, String skinId) {
            game.put(uuid, premium);
        }
        @Override public String revertPremium(String owner, String name, Consumer<String> beforeCommit) {
            String uuid = skins.get(name.toLowerCase(Locale.ROOT)).uuid();
            beforeCommit.accept(game.get(uuid));
            game.put(uuid, "");
            return uuid;
        }
    };
    final Map<String, MojangNames.Premium> mojang = new HashMap<>(Map.of("s1premium", new MojangNames.Premium("S1Premium", PREMIUM)));

    ProvisionService service() {
        return new ProvisionService(context, new ProvisionRepository(store), new ProvisionSettings(store),
                name -> false, name -> Optional.ofNullable(mojang.get(name.toLowerCase(Locale.ROOT)))).withGameProfiles(() -> profiles);
    }

    Optional<String> launcherOwner(String premium) {
        return identities.findUserId("official-minecraft", "mojang", premium);
    }

    Map<String, Object> link(String premium) {
        return docs.entrySet().stream().filter(row -> row.getKey().startsWith("identity_links:")).map(Map.Entry::getValue)
                .filter(row -> premium.equals(row.get("externalId"))).findFirst().orElse(Map.of());
    }

    Object status(String premium) {
        return link(premium).get("status");
    }

    // ---------- 正版识别 ----------

    @Test void premiumActivationIsRecognisedByTheLauncher() {
        var record = service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", PREMIUM.toUpperCase(Locale.ROOT));
        assertEquals(Optional.of(OWNER), launcherOwner(PREMIUM), "启动器按这条关联判断是否已开通");
        assertEquals("S1Premium", link(PREMIUM).get("label"));
        assertEquals("registration-provision", link(PREMIUM).get("source"));
        assertEquals(PREMIUM, record.get("premiumUuid"));
        assertEquals(PREMIUM, skinPremium.get(record.get("profileUuid")), "默认使用正版皮肤");
    }

    @Test void offlineActivationRegistersNothing() {
        service().completePrimary(OWNER, "S1Offline", "synthetic-pass-1", "");
        assertTrue(docs.keySet().stream().noneMatch(key -> key.startsWith("identity_links:")));
        assertTrue(skinPremium.isEmpty());
    }

    @Test void uuidSentAfterActivationIsNotTrusted() {
        service().completePrimary(OWNER, "S1Offline", "synthetic-pass-1", "");
        var again = service().completePrimary(OWNER, "S1Offline", "synthetic-pass-1", STRANGER); // 已开通，不再核对正版
        assertTrue(launcherOwner(STRANGER).isEmpty(), "不能把别人的正版账号登记到自己名下");
        assertNull(again.get("premiumUuid"));
        assertTrue(skinPremium.isEmpty());
    }

    @Test void activationStillSucceedsWithoutTheIdentityService() {
        identityService = null;
        assertEquals(true, service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", PREMIUM).get("gameLoginReady"));
        assertTrue(launcherOwner(PREMIUM).isEmpty());
        assertEquals(1, skinPremium.size(), "一处失败不影响另一处");
    }

    @Test void olderIdentityPluginDoesNotBreakActivation() {
        identityService = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{AccountIdentityApi.class},
                (p, m, a) -> { throw new NoSuchMethodError(m.getName()); });
        assertEquals(true, service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", PREMIUM).get("gameLoginReady"));
    }

    @Test void chosenLibrarySkinIsKept() {
        var chosen = role(OWNER, "S1Premium", "a7".repeat(16), new PluginSkinTexture("hash", "自选", "skin", "default", "image/png", 1L, "k", false));
        service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", PREMIUM);
        assertEquals(Optional.of(OWNER), launcherOwner(PREMIUM));
        assertNull(skinPremium.get(chosen.uuid()), "登记会把自选皮肤换成正版皮肤");
    }

    @Test void premiumLinkedToAnotherAccountIsRefusedBeforeAnythingIsCreated() {
        identities.upsertOfficial(OTHER, PREMIUM, "OldName", "yudream-skin");
        var ex = assertThrows(IllegalStateException.class, () -> service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", PREMIUM));
        assertTrue(ex.getMessage().contains("已关联其他官网账号"), ex.getMessage());
        assertTrue(skins.isEmpty() && game.isEmpty(), "不留下角色和游戏档案");
        assertEquals(Optional.of(OTHER), launcherOwner(PREMIUM));
    }

    @Test void officialRoleIsRegisteredUnderItsOwnUuid() {
        role(OWNER, "S1Premium", STRANGER, null); // 微软绑定后改过名，这个名字现在属于另一个正版账号
        officialRoles.add(STRANGER);
        var record = service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", PREMIUM);
        assertEquals(STRANGER, game.get(STRANGER));
        assertEquals(STRANGER, record.get("premiumUuid"));
        assertEquals(Optional.of(OWNER), launcherOwner(STRANGER));
        assertTrue(launcherOwner(PREMIUM).isEmpty());
    }

    // ---------- 停用后重新开通 ----------

    @Test void reopeningRegistersALinkThatWasNeverWritten() {
        var main = role(OWNER, "S1Premium");
        var repository = new ProvisionRepository(store);
        repository.save(OWNER, new LinkedHashMap<>(Map.of("id", OWNER, "profileUuid", main.uuid(), "profileName", "S1Premium", "gameLoginLocked", true)));
        repository.saveLock(main.uuid(), Map.of("premiumId", PREMIUM));
        service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", "");
        assertEquals(Optional.of(OWNER), launcherOwner(PREMIUM));

        var alt = role(OWNER, "S1Alt");
        repository.saveLock(alt.uuid(), Map.of("premiumId", STRANGER));
        service().ensureAlt(OWNER, "S1Alt", "synthetic-pass-2");
        assertEquals(Optional.of(OWNER), launcherOwner(STRANGER), "停用前快照里的正版身份，小号同样恢复");
    }

    // ---------- 取消正版 ----------

    @Test void goingBackToOfflineReleasesTheLink() {
        var record = service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", PREMIUM);
        service().revertPremium(OWNER, "S1Premium", "S1Premium");
        assertEquals("RELEASED", status(PREMIUM));
        assertTrue(launcherOwner(PREMIUM).isEmpty());
        assertNull(skinPremium.get(record.get("profileUuid")));

        assertThrows(IllegalStateException.class, () -> service().completePrimary(OTHER, "S1Premium", "synthetic-pass-1", PREMIUM),
                "转回离线保留角色名，同名仍被占用");
        mojang.put("s1renamed", new MojangNames.Premium("S1Renamed", PREMIUM));
        service().completePrimary(OTHER, "S1Renamed", "synthetic-pass-1", PREMIUM);
        assertEquals(Optional.of(OTHER), launcherOwner(PREMIUM), "正版本人换名后可以开通，释放的关联归本人");
    }

    // ---------- 管理员撤销 ----------

    @Test void linkRevokedByAnAdminStaysRevoked() {
        service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", PREMIUM);
        identities.adminUnlink((String) link(PREMIUM).get("id"), "admin", "测试撤销");

        var repository = new ProvisionRepository(store);
        var locked = new LinkedHashMap<>(repository.find(OWNER).orElseThrow());
        locked.put("gameLoginLocked", true);
        locked.put("gameLoginReady", false);
        repository.save(OWNER, locked);
        repository.saveLock((String) locked.get("profileUuid"), Map.of("premiumId", PREMIUM));
        assertEquals(true, service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", "").get("gameLoginReady"), "照常重新开通");
        assertEquals("REVOKED", status(PREMIUM), "重新开通不恢复");

        service().revertPremium(OWNER, "S1Premium", "S1Premium");
        assertEquals("REVOKED", status(PREMIUM), "转回离线也不会改成可以重新关联的状态");
        skins.clear();
        docs.remove("provision_operations:" + OWNER);
        service().completePrimary(OWNER, "S1Premium", "synthetic-pass-1", PREMIUM);
        assertEquals("REVOKED", status(PREMIUM), "重新注册也不恢复");
        assertTrue(launcherOwner(PREMIUM).isEmpty());
    }
}
