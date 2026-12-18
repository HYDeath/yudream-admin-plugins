package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.registrationprovision.api.WebsiteRoles;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingService;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import online.yudream.plugin.qqrobot.domain.BindSettings;
import online.yudream.plugin.qqrobot.domain.GroupSettings;

import java.lang.reflect.Proxy;
import java.util.*;

/** 退群与关联测试共用的合成数据与假端口；不连数据库。42 = member-a（已关联），77 = 未关联。 */
abstract class GroupLeaveFixture {
    static final String MAIN = "00000000-0000-4000-8000-0000000000a1", ALT = "00000000-0000-4000-8000-0000000000a2";
    static final String OTHER = "00000000-0000-4000-8000-0000000000b1";
    static final PluginMessagingIdentity MEMBER =
            new PluginMessagingIdentity("official", "member_openid", "member-a", "app", "group-1", "conn-1");

    final Map<String, Map<String, Object>> docs = new LinkedHashMap<>();
    @SuppressWarnings("unchecked")
    final PluginDocumentStore store = proxy(PluginDocumentStore.class, (name, a) -> switch (name) {
        case "save" -> { var row = new LinkedHashMap<>((Map<String, Object>) a[2]); row.put("id", a[1]); docs.put(a[0] + "/" + a[1], row); yield row; }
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
        case "findById" -> Optional.of(user((Long) a[0]));
        case "findByMessagingIdentity" -> identities.entrySet().stream()
                .filter(row -> row.getValue().stream().anyMatch(stored -> WebsiteGameBinding.sameMessagingIdentity(stored, (PluginMessagingIdentity) a[0]))).map(row -> user(row.getKey())).findFirst();
        case "listMessagingIdentities" -> identities.getOrDefault((Long) a[0], List.of());
        case "bindMessagingIdentityOnce" -> {
            if (identities.entrySet().stream().anyMatch(row -> !row.getKey().equals(a[0]) && row.getValue().contains(a[1])))
                throw new IllegalStateException("该消息身份已绑定其他账号");
            // 与宿主一致：每个官方连接只保留最新的一个群身份
            identities.merge((Long) a[0], List.of((PluginMessagingIdentity) a[1]), (left, right) -> {
                var all = new ArrayList<>(left);
                all.removeIf(row -> "official".equals(row.protocol()) && Objects.equals(row.connectionId(), right.getFirst().connectionId()));
                all.addAll(right); return all; });
            yield null;
        }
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
    final PluginUserService siteUsers = LinkedUsers.overlay(users, () -> this.links);
    final Map<Long, String> standing = new LinkedHashMap<>(Map.of(42L, "APPROVED", 77L, "APPROVED", 88L, "APPROVED"));
    final BindingService bindings = new BindingService(store, settings, siteUsers, java.time.Clock.systemUTC());
    final TestClock clock = new TestClock();
    final Deque<String> digits = new ArrayDeque<>();
    final List<String> sent = new ArrayList<>();
    final PluginMessagingService messaging = proxy(PluginMessagingService.class, (name, a) -> {
        if (!name.equals("send")) throw new UnsupportedOperationException(name);
        sent.add(((online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest) a[0]).content().content());
        return java.util.concurrent.CompletableFuture.completedFuture(null);
    });
    QqLinkService links;
    GroupLeaveService leaves;
    QqBotService bot = bot();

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

    void mode(String mode) {
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.put("groupLeaveMode", mode);
        settings.saveBindSettings(BindSettings.fromDocument(document));
    }

    /** 等满 10 分钟并检查；查询失败时再给足重试时间。 */
    void expire() {
        for (int round = 0; round < 4; round++) {
            clock.advance(round == 0 ? GroupLeaveService.WAIT : 61_000);
            leaves.tick();
        }
    }

    void leaveAndWait(PluginEvent event) {
        bot.onEvent(event);
        expire();
    }

    QqBotService bot() {
        mode("lock");
        settings.saveGroup(GroupSettings.defaults("group-1"));
        var defaults = online.yudream.plugin.qqrobot.domain.QqBotSettings.defaults();
        settings.saveBotSettings(new online.yudream.plugin.qqrobot.domain.QqBotSettings(true, "102000000", defaults.appSecretRef(),
                defaults.webhookPath(), defaults.apiBase(), true, true, true,
                defaults.friendAddMessage(), defaults.groupAddMessage(), true));
        return start();
    }

    /** 相当于插件（后端）重启：内存状态清空，只剩已落库的内容。 */
    QqBotService start() {
        var website = new WebsiteGameBinding(context, null, bindings);
        bindings.gameLoginRevoker(website::revokeGameLogin);
        var service = new QqBotService(settings, new BindCodeService(), notices, null, bindings, name -> Optional.empty(), new QqApiClient());
        service.attachWebsiteBinding(website);
        service.attachSiteBindings(siteUsers, null);
        service.attachMessaging(messaging);
        links = new QqLinkService(store, online.yudream.plugin.qqrobot.bootstrap.QqRobotPluginTestAccess.accounts(users),
                online.yudream.plugin.qqrobot.bootstrap.QqRobotPluginTestAccess.groups(settings),
                owner -> GroupEntryGate.accountRefusal(standing.getOrDefault(owner, "APPROVED")), clock,
                () -> digits.isEmpty() ? "604817" : digits.poll());
        leaves = service.groupLeaves(store, clock);
        service.attachGroupLink(links, leaves, null);
        leaves.resume();
        return service;
    }

    static final class TestClock extends java.time.Clock {
        long now = 1_800_000_000_000L;
        void advance(long millis) { now += millis; }
        @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
        @Override public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public java.time.Instant instant() { return java.time.Instant.ofEpochMilli(now); }
    }

    /** 字段与后端 MilkyPluginEventDispatcher 发布的官方机器人退群事件一致。 */
    PluginEvent leave(String member, String group, String connection, String protocol) {
        return new PluginEvent(String.valueOf(clock.now / 1000), "group_member_decrease", "milky", member, group, null, null, null,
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
        return type.cast(Proxy.newProxyInstance(GroupLeaveFixture.class.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> call.on(method.getName(), args)));
    }
}
