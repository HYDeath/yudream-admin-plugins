package online.yudream.base.plugin.registrationprovision.application;

import java.lang.reflect.Proxy;
import java.util.*;
import online.yudream.base.plugin.registrationprovision.api.QqGroupMembership;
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
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic in-process contracts only (BUG-011): no real user, skin store or YGLogin database. */
class ProvisionNameClaimTest {
    final Map<String, Map<String, Object>> docs = new HashMap<>();
    final PluginDocumentStore store = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginDocumentStore.class}, (p, m, a) -> switch (m.getName()) {
                case "save" -> { var copy = new LinkedHashMap<>((Map<String, Object>) a[2]); docs.put(a[0] + ":" + a[1], copy); yield copy; }
                case "findById" -> Optional.ofNullable(docs.get(a[0] + ":" + a[1]));
                default -> throw new UnsupportedOperationException(m.getName());
            });
    final Map<String, PluginSkinProfile> skins = new LinkedHashMap<>();
    final PluginSkinService skin = (PluginSkinService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginSkinService.class}, (p, m, a) -> switch (m.getName()) {
                case "findProfileByName" -> Optional.ofNullable(skins.get(((String) a[0]).toLowerCase(Locale.ROOT)));
                case "findProfileByUuid" -> skins.values().stream().filter(profile -> profile.uuid().equals(a[0])).findFirst();
                case "createPlayerForOwner" -> {
                    var created = new PluginSkinProfile(UUID.randomUUID().toString().replace("-", ""), (String) a[1], (String) a[0], null, null, 0L);
                    skins.put(created.name().toLowerCase(Locale.ROOT), created);
                    yield created;
                }
                default -> throw new UnsupportedOperationException(m.getName());
            });
    boolean approved = true;
    QqGroupMembership.Link link = QqGroupMembership.Link.LINKED;
    QqGroupMembership membership = new QqGroupMembership() {
        @Override public Status status(String owner) { return Status.UNKNOWN; }
        @Override public Link link(String owner) { return link; }
    };
    final RegistrationReviewApi review = userId -> Optional.of(new RegistrationReviewApi.Admission(userId, approved ? "approved" : "pending", approved, approved, "triple", 1L));
    final PluginUserService users = (PluginUserService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginUserService.class}, (proxy, method, args) -> {
                if (!method.getName().equals("findById")) throw new UnsupportedOperationException(method.getName());
                return Optional.of(new PluginUserProfile((Long) args[0], "fixture", null, null, null, null, null, "ACTIVE"));
            });
    final FrameworkServices framework = (FrameworkServices) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{FrameworkServices.class}, (proxy, method, args) -> {
                if (!method.getName().equals("users")) throw new UnsupportedOperationException(method.getName());
                return users;
            });
    final PluginContext context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginContext.class}, (p, m, a) -> switch (m.getName()) {
                case "service" -> switch ((String) a[0]) {
                    case "registration-review" -> Optional.of(review);
                    case "yudream-skin" -> Optional.of(skin);
                    // 与宿主一致：未声明依赖的插件直接拒绝（本插件不能声明 qqrobot，会成环）
                    case "qqrobot" -> throw new IllegalStateException("插件未声明依赖: qqrobot");
                    default -> Optional.empty();
                };
                case "services" -> membership == null ? List.of() : List.of(membership);
                case "dependencyAvailable" -> true;
                case "framework" -> framework;
                default -> throw new UnsupportedOperationException(m.getName());
            });
    final Set<String> yglogin = new HashSet<>(Set.of("s1oldplayer"));
    /** 合成正版名表（小写名 → 准确名 + UUID）；mojangDown=true 模拟正版接口不可用。 */
    final Map<String, MojangNames.Premium> mojang = new HashMap<>();
    boolean mojangDown = false;
    ProvisionService service() {
        return new ProvisionService(context, new ProvisionRepository(store), new ProvisionSettings(store),
                name -> yglogin.contains(name.toLowerCase(Locale.ROOT)),
                name -> {
                    if (mojangDown) throw new IllegalStateException("暂时无法查询正版状态，请稍后重试");
                    return Optional.ofNullable(mojang.get(name.toLowerCase(Locale.ROOT)));
                });
    }

    static final String PREMIUM_UUID = "0123456789abcdef0123456789abcdef";

    @Test void premiumNameWithoutClaimIsRefused() {
        mojang.put("s1premium", new MojangNames.Premium("S1Premium", PREMIUM_UUID));
        var ex = assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "S1Premium", "synthetic-pass-1", ""));
        assertTrue(ex.getMessage().contains("正版玩家名"), ex.getMessage());
        assertTrue(skins.isEmpty(), "no skin profile may be created for a premium name the player does not claim");
    }

    @Test void premiumCaseVariantIsRefusedEvenWithClaim() {
        mojang.put("s1premium", new MojangNames.Premium("S1Premium", PREMIUM_UUID));
        var ex = assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "s1premium", "synthetic-pass-1", PREMIUM_UUID));
        assertTrue(ex.getMessage().contains("大小写"), ex.getMessage());
        assertTrue(skins.isEmpty());
    }

    @Test void claimMustMatchMojangUuid() {
        mojang.put("s1premium", new MojangNames.Premium("S1Premium", PREMIUM_UUID));
        var ex = assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "S1Premium", "synthetic-pass-1", "ffffffffffffffffffffffffffffffff"));
        assertTrue(ex.getMessage().contains("不符"), ex.getMessage());
        var bad = assertThrows(IllegalArgumentException.class, () -> service().completePrimary("1001", "S1Premium", "synthetic-pass-1", "not-a-uuid"));
        assertEquals("正版 UUID 无效", bad.getMessage());
    }

    @Test void claimOnOfflineNameIsRefused() {
        var ex = assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "S1Offline", "synthetic-pass-1", PREMIUM_UUID));
        assertTrue(ex.getMessage().contains("不是正版玩家名"), ex.getMessage());
        assertTrue(skins.isEmpty());
    }

    @Test void mojangOutageBlocksPremiumClaimButNotOfflineNames() {
        mojangDown = true;
        var ex = assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "S1Any", "synthetic-pass-1", PREMIUM_UUID));
        assertTrue(ex.getMessage().contains("正版状态"), ex.getMessage());
        // 离线名不因外部接口故障阻塞：照常走到共享登录库核对（这里是老玩家名 → 老玩家关联提示）
        var old = assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "S1OldPlayer", "synthetic-pass-1", ""));
        assertEquals("游戏档案已存在，请使用老玩家关联流程", old.getMessage());
    }

    @Test void oldPlayerNameIsRefusedWithoutCreatingSkinProfile() {
        var ex = assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "S1OldPlayer", "synthetic-pass-1"));
        assertEquals("游戏档案已存在，请使用老玩家关联流程", ex.getMessage());
        assertTrue(skins.isEmpty(), "no skin profile may be created for an existing game profile");
        assertThrows(IllegalStateException.class, () -> service().provision("1001", "S1OldPlayer"));
        assertTrue(skins.isEmpty());
    }

    @Test void firstOpeningNeedsAGroupLink() {
        link = QqGroupMembership.Link.NOT_LINKED;
        var ex = assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "S1FreshName", "synthetic-pass-1", ""));
        assertTrue(ex.getMessage().contains("请先加入并关联 QQ 群"), ex.getMessage());
        assertTrue(skins.isEmpty(), "被拒时不建角色");
        assertEquals(true, service().status("1001").get("requireQqLink"));
    }

    @Test void unknownLinkStateOrOldQqrobotIsRefused() {
        membership = owner -> QqGroupMembership.Status.IN_GROUP; // 旧版实现没有 link
        var ex = assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "S1FreshName", "synthetic-pass-1", ""));
        assertTrue(ex.getMessage().contains("暂时无法确认 QQ 群关联状态"), ex.getMessage());
        membership = null;
        assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "S1FreshName", "synthetic-pass-1", ""));
        assertTrue(skins.isEmpty());
    }

    @Test void linkRequirementCanBeTurnedOff() {
        link = QqGroupMembership.Link.NOT_LINKED;
        new ProvisionSettings(store).update(Map.of("requireQqLink", false));
        var ex = assertThrows(IllegalStateException.class, () -> service().completePrimary("1001", "S1OldPlayer", "synthetic-pass-1", ""));
        assertEquals("游戏档案已存在，请使用老玩家关联流程", ex.getMessage(), "越过关联检查，走到后面的核对");
        assertThrows(IllegalArgumentException.class, () -> new ProvisionSettings(store).update(Map.of("requireQqLink", "no")));
    }

    @Test void freshNameStillCreatesOwnedSkinProfile() {
        var record = service().provision("1001", "S1FreshName");
        assertEquals("S1FreshName", record.get("profileName"));
        assertEquals("1001", skins.get("s1freshname").ownerId());
    }

    @Test void ownExistingSkinProfileIsReusedOnRetry() {
        service().provision("1001", "S1Retry");
        yglogin.add("s1retry"); // e.g. YGLogin row written by an earlier, partially completed attempt
        var record = service().provision("1001", "S1Retry");
        assertEquals(skins.get("s1retry").uuid(), record.get("profileUuid"));
        assertEquals(1, skins.size());
    }

    @Test void serverAddressOnlyForProvisionedAdmittedPlayers() {
        new ProvisionSettings(store).update(Map.of("serverAddress", "play.example.test", "serverNote", "note"));
        var service = service();
        var record = service.provision("1001", "AddrPlayer");
        assertFalse(service.status("1001").containsKey("serverAddress"), "no address before the game account is opened");
        record.put("gameLoginReady", true);
        new ProvisionRepository(store).save("1001", record);
        assertEquals("play.example.test", service.status("1001").get("serverAddress"));
        approved = false;
        assertFalse(service.status("1001").containsKey("serverAddress"), "no address once the review is revoked");
    }

    @Test void renamedPrimaryKeepsItsReviewAndOldNameGrantsNoAdmission() {
        var service = service();
        var record = service.provision("1001", "FirstName");
        String uuid = skins.get("firstname").uuid();
        record.put("gameLoginReady", true);
        new ProvisionRepository(store).save("1001", record);
        assertEquals(Decision.APPROVED, service.decision("NewName", uuid.toUpperCase(Locale.ROOT)));
        assertEquals(Decision.UNKNOWN, service.decision("FirstName", UUID.randomUUID().toString()));
        approved = false;
        assertEquals(Decision.DENIED, service.decision("NewName", uuid));
        assertEquals(Decision.DENIED, service.decision("FirstName", ""));
    }
}
