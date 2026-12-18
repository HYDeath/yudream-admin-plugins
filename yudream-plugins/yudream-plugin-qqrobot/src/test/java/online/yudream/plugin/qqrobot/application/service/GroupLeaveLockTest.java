package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.registrationprovision.api.WebsiteRoles;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import online.yudream.plugin.qqrobot.domain.BindSettings;
import online.yudream.plugin.qqrobot.domain.GroupSettings;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 退群停用以官网账号为准：官网开通的主号没有 qqrobot 绑定记录，也必须被停用。合成数据，不连数据库。 */
class GroupLeaveLockTest {
    static final String MAIN = "00000000-0000-4000-8000-0000000000a1", ALT = "00000000-0000-4000-8000-0000000000a2";
    static final String OTHER = "00000000-0000-4000-8000-0000000000b1";
    static final PluginMessagingIdentity MEMBER =
            new PluginMessagingIdentity("official", "member_openid", "member-a", "app", "group-1", "conn-1");

    final Map<String, Map<String, Object>> docs = new LinkedHashMap<>();
    @SuppressWarnings("unchecked")
    final PluginDocumentStore store = proxy(PluginDocumentStore.class, (name, a) -> switch (name) {
        case "save" -> { docs.put(a[0] + "/" + a[1], (Map<String, Object>) a[2]); yield a[2]; }
        case "findById" -> Optional.ofNullable(docs.get(a[0] + "/" + a[1]));
        case "findAll" -> page(a[0], (int) a[1], (int) a[2], row -> true);
        case "findByField" -> page(a[0], (int) a[3], (int) a[4], row -> Objects.equals(row.get(a[1]), a[2]));
        case "delete" -> { docs.remove(a[0] + "/" + a[1]); yield null; }
        default -> 0L;
    });
    final SettingsService settings = new SettingsService(store);
    final NoticeService notices = new NoticeService(store);
    final Map<Long, List<PluginMessagingIdentity>> identities = new LinkedHashMap<>(Map.of(42L, List.of(MEMBER)));
    final PluginUserService users = proxy(PluginUserService.class, (name, a) -> switch (name) {
        case "findByMessagingIdentity" -> identities.entrySet().stream()
                .filter(row -> row.getValue().contains(a[0])).map(row -> user(row.getKey())).findFirst();
        case "listMessagingIdentities" -> identities.getOrDefault((Long) a[0], List.of());
        default -> throw new UnsupportedOperationException(name);
    });
    final List<String> locked = new ArrayList<>();
    final Set<String> done = new HashSet<>();
    final Set<String> broken = new HashSet<>();
    boolean rolesDown = false;
    final WebsiteRoles roles = proxy(WebsiteRoles.class, (name, a) -> switch (name) {
        case "revokeGameLogin" -> {
            if (broken.contains(a[1])) throw new IllegalStateException("游戏登录停用失败，请稍后重试或联系管理员");
            if (a[0] != null && all().stream().anyMatch(row -> row.uuid().equals(a[1]) && !row.owner().equals(a[0])))
                throw new IllegalStateException("该游戏档案不属于当前官网账号，请联系管理员");
            if (done.add((String) a[1])) locked.add(a[0] + ":" + a[1]);
            yield null;
        }
        case "roleLogins" -> {
            if (rolesDown) throw new IllegalStateException("游戏档案暂时无法读取");
            yield all().stream().filter(row -> row.owner().equals(a[0])).toList();
        }
        case "roleLogin" -> {
            if (rolesDown) throw new IllegalStateException("游戏档案暂时无法读取");
            yield all().stream().filter(row -> row.uuid().equals(a[0])).findFirst();
        }
        default -> throw new UnsupportedOperationException(name);
    });
    final PluginContext context = proxy(PluginContext.class, (name, a) -> switch (name) {
        case "dependencyAvailable" -> "registration-provision".equals(a[0]);
        case "service" -> "registration-provision".equals(a[0]) ? Optional.of(roles) : Optional.empty();
        default -> throw new UnsupportedOperationException(name);
    });
    final BindingService bindings = new BindingService(store, settings, users, java.time.Clock.systemUTC());
    final QqBotService bot = bot();

    @Test
    void provisionedPrimaryWithoutBindingRecordIsLocked() {
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of("42:" + MAIN, "42:" + ALT), locked);
        assertEquals(List.of("QQ 退群停用"), titles());
        assertTrue(message(0).contains("Main、Alt"), message(0));
        assertFalse(message(0).contains("member-a"), "成员标识须打码");
    }

    @Test
    void repeatedLeaveLocksOnceAndStaysQuiet() {
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(2, locked.size());
        assertEquals(1, titles().size());
    }

    @Test
    void bindingRecordsOnlySupplementTheSiteAccount() {
        bindings.bindWithResult("member-a", "", "Main", "", "group-1", "conn-1", "official", MAIN);
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of("42:" + MAIN, "42:" + ALT), locked, "绑定记录不会造成重复停用");
        assertTrue(bindings.findByPlayer("Main").isEmpty());
    }

    @Test
    void unknownIdentityLocksNobodyAndTellsAdmin() {
        bindings.bindWithResult("stranger", "", "Other", "", "group-1", "conn-1", "official", OTHER);
        bindings.bindWithResult("stranger", "", "Legacy", "", "group-1", "conn-1", "official", "00000000-0000-4000-8000-0000000000c1");
        bot.onEvent(leave("stranger", "group-1", "conn-1", "official"));
        assertTrue(locked.isEmpty());
        assertTrue(bindings.findByPlayer("Other").isPresent(), "属于官网角色的绑定保留，等管理员核对");
        assertTrue(bindings.findByPlayer("Legacy").isEmpty(), "不属于官网角色的旧绑定照常解除");
        assertEquals(List.of("QQ 退群未对应官网账号"), titles());
        assertTrue(message(0).contains("Other") && message(0).contains("未停用任何游戏登录"), message(0));
    }

    @Test
    void sameOpenidInAnotherGroupOrConnectionIsNotThisPerson() {
        settings.saveGroup(GroupSettings.defaults("group-2"));
        bot.onEvent(leave("member-a", "group-2", "conn-1", "official"));
        bot.onEvent(leave("member-a", "group-1", "conn-2", "official"));
        assertTrue(locked.isEmpty());
        assertEquals(Set.of("QQ 退群未对应官网账号"), Set.copyOf(titles()));
    }

    @Test
    void oneFailedRoleIsKeptAndReportedOthersStillLocked() {
        bindings.bindWithResult("member-a", "", "Main", "", "group-1", "conn-1", "official", MAIN);
        broken.add(MAIN);
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of("42:" + ALT), locked);
        assertTrue(bindings.findByPlayer("Main").isPresent(), "停用失败保留绑定");
        assertEquals(Set.of("QQ 退群停用", "QQ 退群停用未完成"), Set.copyOf(titles()));
        assertEquals(2, titles().size());
    }

    @Test
    void roleLookupFailureChangesNothingAndTellsAdmin() {
        bindings.bindWithResult("member-a", "", "Main", "", "group-1", "conn-1", "official", MAIN);
        rolesDown = true;
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertTrue(locked.isEmpty());
        assertTrue(bindings.findByPlayer("Main").isPresent());
        assertEquals(List.of("QQ 退群解绑未完成"), titles());
    }

    @Test
    void bindingPointingAtAnotherAccountsRoleIsNotLocked() {
        bindings.bindWithResult("member-a", "", "Other", "", "group-1", "conn-1", "official", OTHER);
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of("42:" + MAIN, "42:" + ALT), locked);
        assertTrue(bindings.findByPlayer("Other").isPresent());
        assertTrue(titles().contains("QQ 退群解绑未完成"));
    }

    @Test
    void switchOffKeepsEverything() {
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.put("autoUnbindOnGroupLeave", false);
        settings.saveBindSettings(BindSettings.fromDocument(document));
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertTrue(locked.isEmpty());
        assertTrue(titles().isEmpty());
    }

    List<WebsiteRoles.RoleLogin> all() {
        return List.of(role(42, MAIN, "Main", true), role(42, ALT, "Alt", false), role(77, OTHER, "Other", true));
    }

    WebsiteRoles.RoleLogin role(long owner, String uuid, String name, boolean primary) {
        return new WebsiteRoles.RoleLogin(String.valueOf(owner), uuid, name, primary, done.contains(uuid), "");
    }

    List<String> titles() {
        return notices.active().stream().map(row -> String.valueOf(row.get("title"))).toList();
    }

    String message(int index) {
        return String.valueOf(notices.active().get(index).get("message"));
    }

    QqBotService bot() {
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.put("autoUnbindOnGroupLeave", true);
        settings.saveBindSettings(BindSettings.fromDocument(document));
        settings.saveGroup(GroupSettings.defaults("group-1"));
        var defaults = online.yudream.plugin.qqrobot.domain.QqBotSettings.defaults();
        settings.saveBotSettings(new online.yudream.plugin.qqrobot.domain.QqBotSettings(true, "102000000", defaults.appSecretRef(),
                defaults.webhookPath(), defaults.apiBase(), true, true, true,
                defaults.friendAddMessage(), defaults.groupAddMessage(), true));
        var website = new WebsiteGameBinding(context, null, bindings);
        bindings.gameLoginRevoker(website::revokeGameLogin);
        var service = new QqBotService(settings, new BindCodeService(), notices, null, bindings, name -> Optional.empty(), new QqApiClient());
        service.attachWebsiteBinding(website);
        service.attachSiteBindings(users, null);
        return service;
    }

    /** 字段与后端 MilkyPluginEventDispatcher 发布的官方机器人退群事件一致。 */
    static PluginEvent leave(String member, String group, String connection, String protocol) {
        return new PluginEvent("1", "group_member_decrease", "milky", member, group, null, null, null,
                Map.of("protocol", protocol, "appId", "app", "identityType", "member_openid", "groupOpenid", group),
                "group_member_decrease",
                Map.of("group_id", group, "user_id", member), connection, "bot-1", "event-1");
    }

    static PluginUserProfile user(Long id) {
        return new PluginUserProfile(id, "fixture", null, null, null, null, null, "ACTIVE");
    }

    List<Map<String, Object>> page(Object collection, int page, int size, java.util.function.Predicate<Map<String, Object>> match) {
        return docs.entrySet().stream().filter(row -> row.getKey().startsWith(collection + "/")).map(Map.Entry::getValue)
                .filter(match).skip((long) (page - 1) * size).limit(size).toList();
    }

    interface Call { Object on(String name, Object[] args); }

    static <T> T proxy(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(GroupLeaveLockTest.class.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> call.on(method.getName(), args)));
    }
}
