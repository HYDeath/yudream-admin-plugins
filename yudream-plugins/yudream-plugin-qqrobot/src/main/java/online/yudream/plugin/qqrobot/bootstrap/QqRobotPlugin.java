package online.yudream.plugin.qqrobot.bootstrap;

import online.yudream.base.plugin.spi.annotation.PluginFrontend;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginRoute;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.base.plugin.spi.ws.PluginWsHandshake;
import online.yudream.base.plugin.spi.ws.PluginWsHandler;
import online.yudream.base.plugin.spi.ws.PluginWsSession;
import online.yudream.base.plugin.spi.system.messaging.PluginInteractionFilter;
import online.yudream.plugin.qqrobot.application.service.BindCodeService;
import online.yudream.plugin.qqrobot.application.service.AvatarService;
import online.yudream.plugin.qqrobot.application.service.BindingService;
import online.yudream.plugin.qqrobot.application.service.GroupService;
import online.yudream.plugin.qqrobot.application.service.ItemCardRenderer;
import online.yudream.plugin.qqrobot.application.service.InventoryPreview;
import online.yudream.plugin.qqrobot.application.service.MinecraftServerDirectory;
import online.yudream.plugin.qqrobot.application.service.NoticeService;
import online.yudream.plugin.qqrobot.application.service.QqBotService;
import online.yudream.plugin.qqrobot.application.service.RegistrationReviewIntegration;
import online.yudream.plugin.qqrobot.application.service.RenderSupport;
import online.yudream.plugin.qqrobot.application.service.ResourceService;
import online.yudream.plugin.qqrobot.application.service.ServerListData;
import online.yudream.plugin.qqrobot.application.service.SettingsService;
import online.yudream.plugin.qqrobot.application.service.TemplateService;
import online.yudream.plugin.qqrobot.bridge.BridgeHub;
import online.yudream.plugin.qqrobot.interfaces.controller.QqRobotController;
import online.yudream.plugin.qqrobot.interfaces.controller.QqRobotHttpFacade;
import online.yudream.plugin.qqrobot.interfaces.controller.QqBotController;

import java.util.List;

@PluginSpec(code = QqRobotPlugin.CODE, name = "QQ机器人", version = QqRobotPlugin.VERSION,
        description = "QQ 机器人接入、绑定与群组管理、图片模板、资源市场、背包与潜影盒渲染，并为服务端插件提供桥接",
        icon = "i-ri:robot-2-line")
@PluginPermissions({
        @PluginPermission(code = "plugin:qqrobot:my-accounts", name = "管理自己的游戏账号", module = "平台插件", description = "验证自己的消息身份并管理本人游戏角色"),
        @PluginPermission(code = "plugin:qqrobot:view", name = "查询我的游戏账号", module = "平台插件", description = "AI 只读查询当前账号自己的游戏绑定"),
        @PluginPermission(code = QqRobotPlugin.MANAGE_PERMISSION, name = "管理 QQ机器人", module = "平台插件",
                description = "维护 QQ 机器人接入、绑定设置、群组策略、图片模板、资源市场与服务端桥接")
})
@PluginFrontend(moduleName = "qqrobot", menuTitle = "QQ机器人", menuIcon = "i-ri:robot-2-line", menuSort = 64,
        styles = {"style.css"}, routes = {
        @PluginRoute(path = "/platform/plugins/qqrobot/bind", name = "platform-plugin-qqrobot-bind",
                title = "绑定设置", icon = "i-ri:link", component = "qqrobot/BindSettings",
                permission = QqRobotPlugin.MANAGE_PERMISSION, sort = 10),
        @PluginRoute(path = "/platform/plugins/qqrobot/bindings", name = "platform-plugin-qqrobot-bindings",
                title = "绑定管理", icon = "i-ri:links-line", component = "qqrobot/Bindings",
                permission = QqRobotPlugin.MANAGE_PERMISSION, sort = 11),
        @PluginRoute(path = "/platform/plugins/qqrobot/bot", name = "platform-plugin-qqrobot-bot",
                title = "机器人设置", icon = "i-ri:robot-2-line", component = "qqrobot/BotSettings",
                permission = QqRobotPlugin.MANAGE_PERMISSION, sort = 12),
        @PluginRoute(path = "/platform/plugins/qqrobot/commands", name = "platform-plugin-qqrobot-commands",
                title = "指令设置", icon = "i-ri:terminal-box-line", component = "qqrobot/Commands",
                permission = QqRobotPlugin.MANAGE_PERMISSION, sort = 15),
        @PluginRoute(path = "/platform/plugins/qqrobot/groups", name = "platform-plugin-qqrobot-groups",
                title = "群组管理", icon = "i-ri:team-line", component = "qqrobot/Groups",
                permission = QqRobotPlugin.MANAGE_PERMISSION, sort = 20),
        @PluginRoute(path = "/platform/plugins/qqrobot/schedules", name = "platform-plugin-qqrobot-schedules",
                title = "定时消息", icon = "i-ri:timer-line", component = "qqrobot/Schedules",
                permission = QqRobotPlugin.MANAGE_PERMISSION, sort = 25),
        @PluginRoute(path = "/platform/plugins/qqrobot/market", name = "platform-plugin-qqrobot-market",
                title = "资源市场", icon = "i-ri:store-3-line", component = "qqrobot/Market",
                permission = QqRobotPlugin.MANAGE_PERMISSION, sort = 30),
        @PluginRoute(path = "/platform/plugins/qqrobot/bridge", name = "platform-plugin-qqrobot-bridge",
                title = "服务端桥接", icon = "i-ri:server-line", component = "qqrobot/Bridge",
                permission = QqRobotPlugin.MANAGE_PERMISSION, sort = 40),
        @PluginRoute(path = "/platform/plugins/qqrobot/preview", name = "platform-plugin-qqrobot-preview",
                title = "渲染预览", icon = "i-ri:image-line", component = "qqrobot/Preview",
                permission = QqRobotPlugin.MANAGE_PERMISSION, sort = 50),
        @PluginRoute(path = "/platform/plugins/qqrobot/templates", name = "platform-plugin-qqrobot-templates",
                title = "图片模板", icon = "i-ri:image-2-line", component = "qqrobot/Templates",
                permission = QqRobotPlugin.MANAGE_PERMISSION, sort = 45)
})
public class QqRobotPlugin implements YuDreamPlugin {
    public static final String CODE = "qqrobot";
	public static final String VERSION = "0.9.35";
    public static final String MANAGE_PERMISSION = "plugin:qqrobot:manage";

    private BridgeHub bridge;

    @Override
    public void onEnable(PluginContext context) {
        SettingsService settings = new SettingsService(context.documents());
        context.exposeService(online.yudream.plugin.qqrobot.api.QqGroupPolicyApi.class, (groupId, action) -> {
            if (groupId == null || groupId.isBlank()) return true;
            var group = settings.group(groupId);
            return group.enabled() && switch (action) {
                case "bind", "unbind" -> group.bindEnabled();
                case "password" -> group.passwordEnabled();
                default -> group.queryEnabled();
            };
        });
        BindCodeService codes = new BindCodeService();
        // 刚用验证码关联的群身份先只记在本插件，本插件内的身份查询都走这层包装
        var linkRef = new java.util.concurrent.atomic.AtomicReference<online.yudream.plugin.qqrobot.application.service.QqLinkService>();
        var siteUsers = online.yudream.plugin.qqrobot.application.service.LinkedUsers.overlay(context.framework().users(), linkRef::get);
        BindingService bindings = new BindingService(context.documents(), settings, siteUsers, java.time.Clock.systemUTC());
		var myAccounts = new online.yudream.plugin.qqrobot.application.service.MyGameAccountsService(siteUsers, bindings);
		context.registerAiTool(new online.yudream.plugin.qqrobot.application.service.MyGameAccountsAiTool(myAccounts, settings));
		context.registerHttpController(new online.yudream.plugin.qqrobot.interfaces.controller.MyGameAccountsController(myAccounts));
        GroupService groups = new GroupService(settings, context.framework().messaging(),
                context.framework().messagingRaw());
        // 出图统一走宿主「消息渲染」能力（独立 Headless Chromium），插件内不启动浏览器。
        RenderSupport render = new RenderSupport(context.framework().render());
        ResourceService resources = new ResourceService(context.documents(), context.files(), render);
        ItemCardRenderer itemRenderer = new ItemCardRenderer(render);

        NoticeService notices = new NoticeService(context.documents());
        bridge = new BridgeHub(settings, codes, bindings, groups, itemRenderer, context.secrets(),
                message -> {
                    // BridgeHub 用 "类别|正文" 传递语义，避免所有事件都顶着“令牌变更”的标题。
                    int split = message == null ? -1 : message.indexOf('|');
                    String category = split > 0 ? message.substring(0, split) : "通知";
                    String body = split > 0 ? message.substring(split + 1) : message;
                    String title = "令牌".equals(category) ? "QQ机器人 令牌变更" : "QQ机器人 桥接状态";
                    notices.publish("令牌".equals(category) ? "warning" : "info", title, body);
                });
        AvatarService avatars = bridge.avatars();
        InventoryPreview preview = new InventoryPreview(itemRenderer, avatars);
        TemplateService templates = new TemplateService(context.documents(), context.files(), render,
                "/api/plugins/qqrobot/templates", avatars);
        templates.seedDefaults();
        templates.attachBridge(bridge);
        templates.attachBindings(bindings);
        // 服务器在线列表的数据来自 minecraft-server 插件；桥接只补玩家名册。
        ServerListData serverData = new ServerListData(new MinecraftServerDirectory(context));
        serverData.attachBridge(bridge);
        templates.attachServers(serverData);
        // 模板列表在首次渲染前没有封面，启动时后台补一遍，避免市场里是空卡片。
        templates.warmCovers();

        // QQ 官方机器人事件回调（好友添加/群添加/消息）：生成绑定码或以图片回复。
        QqBotService.SecretReader secretReader = name -> {
            try {
                return context.secrets().get(name)
                        .map(bytes -> new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
                        .filter(value -> !value.isBlank());
            } catch (RuntimeException exception) {
                return java.util.Optional.empty();
            }
        };
        RegistrationReviewIntegration registration = new RegistrationReviewIntegration(context, settings);
        registration.attachUsers(siteUsers);
        var websiteBinding = new online.yudream.plugin.qqrobot.application.service.WebsiteGameBinding(context, registration, bindings);
        websiteBinding.attachUsers(siteUsers);
        bindings.primaryLookup(websiteBinding::primaryName);
        bindings.altRevoker(websiteBinding::revokeAlt);
        bindings.gameLoginRevoker(websiteBinding::revokeGameLogin);
        bindings.websiteRoles(websiteBinding::occupyingRoles);
        bindings.playableRoles(websiteBinding::playableRoles);
        avatars.attachLibrary(websiteBinding::gameSkin);
        templates.attachRegistered(websiteBinding::registeredRole);
        var accounts = new online.yudream.plugin.qqrobot.application.service.WebsiteAccountLookup(context);
        var links = new online.yudream.plugin.qqrobot.application.service.QqLinkService(context.documents(),
                linkAccounts(context.framework().users()), linkGroups(settings),
                owner -> online.yudream.plugin.qqrobot.application.service.GroupEntryGate.accountRefusal(accounts.standing(owner)),
                java.time.Clock.systemUTC());
        links.attachReserved(code -> codes.peek(code).isPresent());
        codes.attachReserved(links::activeCode);
        links.onUndone(nickname -> notices.publish("warning", "QQ 关联被玩家否认",
                "玩家在官网否认了 QQ 昵称「" + nickname + "」的关联，已解除。对方可能已经凭验证码进群，请到群里核对。"));
        links.attachUnionOwner(union -> online.yudream.plugin.qqrobot.application.service.UnionProbeService.loginOwner(context, union));
        linkRef.set(links);
        online.yudream.plugin.qqrobot.application.service.GroupMembershipCheck membership = null;
        if (context.dependencyAvailable("registration-provision")) {
            try {
                var users = siteUsers;
                membership = new online.yudream.plugin.qqrobot.application.service.GroupMembershipCheck(
                                () -> settings.groups(1, 100).stream().filter(group -> group.enabled())
                                        .map(group -> group.groupId()).toList(),
                                () -> context.framework().messaging().connections(),
                                owner -> online.yudream.plugin.qqrobot.application.service.GroupMembershipCheck.qqNumbersOf(users, owner),
                                context.framework().messagingRaw(), links);
                membership.attachEntryGate(new online.yudream.plugin.qqrobot.application.service.GroupEntryGate(settings, links,
                        java.time.Clock.systemUTC()), bindings::boundRoles);
                context.exposeService(online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.class, membership);
            } catch (LinkageError error) {
                System.getLogger("qqrobot").log(System.Logger.Level.WARNING,
                        "registration-provision too old for QqGroupMembership: {0}", error.toString());
            }
        }
        // 入群申请核对：由 qqbot-automation 在群策略开启「以官网审核结果为准」时调用
        context.exposeService(online.yudream.plugin.qqrobot.api.QqJoinAdmissionApi.class, (identity, nickname, answers, appliedAt, union) -> {
            var decision = links.admit(identity, nickname, answers, appliedAt, union)
                    .forGroup(settings.joinApproveOnly(identity.groupOpenid()));
            return java.util.Map.of("outcome", decision.outcome().name(), "reason", decision.reason());
        });
        bridge.attachWebsiteBinding(websiteBinding);
        // 注册审核撤销后立即踢出该用户在线的主号与小号（registration-review 缺失时跳过）。
        // 监听器实现 registration-review 的接口，类加载本身就可能失败，所以在调用点兜底。
        try {
            online.yudream.plugin.qqrobot.application.service.RevokeKickListener.register(context, websiteBinding, bridge);
        } catch (LinkageError error) {
            System.getLogger("qqrobot").log(System.Logger.Level.INFO,
                    "registration-review 未加载，跳过撤销踢出联动: " + error);
        }
        context.registerHttpController(new online.yudream.plugin.qqrobot.interfaces.controller.MyAltController(websiteBinding, bridge));
        QqBotService qqBot = new QqBotService(settings, codes, notices, templates, bindings, secretReader,
                new online.yudream.plugin.qqrobot.application.service.QqApiClient(), registration);
        qqBot.attachBridge(bridge);
        qqBot.attachWebsiteBinding(websiteBinding);
        qqBot.attachGroups(groups);
        var leaves = qqBot.groupLeaves(context.documents(), java.time.Clock.systemUTC());
        qqBot.attachGroupLink(links, leaves, membership);
        qqBot.attachKicker(bridge::kickOnline);
        qqBot.attachWitness(new online.yudream.plugin.qqrobot.application.service.QqWitness(
                java.nio.file.Path.of(System.getProperty("qqrobot.witness.file", "/app/config/qq-witness.txt"))));
        context.onDispose(context.interactions().onMessage(new PluginInteractionFilter(
                java.util.Set.of("member_unrecognized"), null, null, null), qqBot::onUnrecognized));
        leaves.alsoRun(() -> {
            links.tick();
            qqBot.kickLegacyGone();
        });
        leaves.start();
        context.onDispose(leaves::stop);
        context.registerHttpController(new online.yudream.plugin.qqrobot.interfaces.controller.QqLinkController(links, leaves));
        // 群成员 union_openid 与官网 QQ 登录是否一致的比对（默认关，只记结果与字段名）
        var probe = new online.yudream.plugin.qqrobot.application.service.UnionProbeService(context, settings, links);
        context.onDispose(context.interactions().onMessage(new PluginInteractionFilter(
                java.util.Set.of("message_receive", "group_member_decrease", "group_member_increase"), null, null, null), probe::onEvent));
        context.onDispose(context.interactions().onNative(new PluginInteractionFilter(
                java.util.Set.of("group_request", "group_member_decrease", "group_member_increase"), null, null, null), probe::onEvent));
        context.registerHttpController(new online.yudream.plugin.qqrobot.interfaces.controller.UnionProbeController(probe));
        var roster = new online.yudream.plugin.qqrobot.application.service.GroupRosterImport(context.documents(),
                () -> settings.groups(1, 100).stream().filter(group -> group.enabled()).map(group -> group.groupId()).toList(),
                () -> context.framework().messaging().connections(), context.framework().messagingRaw(), links);
        roster.start();
        context.onDispose(roster::stop);
        qqBot.attachMessaging(context.framework().messaging());
		qqBot.attachSiteBindings(siteUsers, context.framework().qqBindings());
        // 其它插件的已注册命令由宿主 dispatcher 分发；已发布 SPI 不提供命令重发端口。
        registerInteractions(context, qqBot);
        context.registerHttpController(new QqBotController(qqBot, settings, secretReader));

        context.registerHttpController(new QqRobotController(
                new QqRobotHttpFacade(settings, bindings, codes, groups, resources, bridge, preview, render, notices,
                        templates, context.secrets(), serverData, registration)));
        context.registerWebSocketHandler(BridgeHub.PATH, new BridgeHandler(bridge));

        // 定时群消息（DBot「定时任务」）：随插件启停，卸载时停止调度线程。
        var schedules = new online.yudream.plugin.qqrobot.application.service.ScheduledMessageService(
                context.documents(), groups::sendText, java.time.Clock.systemUTC(),
                (connection, group) -> settings.group(group).effectiveDisplayName());
        context.registerHttpController(new online.yudream.plugin.qqrobot.interfaces.controller.ScheduleController(schedules));
        schedules.start();
        context.onDispose(schedules::stop);
    }

    /** 宿主身份归属：归属须经官网账号身份列表复核；写入不会覆盖已属于其他账号的身份。 */
    static online.yudream.plugin.qqrobot.application.service.QqLinkService.Accounts linkAccounts(
            online.yudream.base.plugin.spi.system.user.PluginUserService users) {
        return new online.yudream.plugin.qqrobot.application.service.QqLinkService.Accounts() {
            @Override
            public java.util.Optional<Long> owner(online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity identity) {
                return BindingService.siteOwner(users, identity);
            }

            @Override
            public List<online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity> identities(Long owner) {
                return users.listMessagingIdentities(owner);
            }

            @Override
            public void bind(Long owner, online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity identity) {
                users.bindMessagingIdentityOnce(owner, identity);
            }
        };
    }

    static online.yudream.plugin.qqrobot.application.service.QqLinkService.Groups linkGroups(SettingsService settings) {
        return new online.yudream.plugin.qqrobot.application.service.QqLinkService.Groups() {
            @Override
            public boolean enabled(String groupId) {
                return settings.configuredGroup(groupId).filter(group -> group.enabled()).isPresent();
            }

            @Override
            public boolean acceptsCode(String groupId) {
                return settings.configuredGroup(groupId).filter(group -> group.enabled() && group.bindEnabled()).isPresent();
            }

            @Override
            public String name(String groupId) {
                return settings.configuredGroup(groupId).map(group -> group.displayName()).filter(name -> !name.isBlank()).orElse("服务器 QQ 群");
            }

            @Override
            public List<online.yudream.plugin.qqrobot.application.service.QqLinkService.JoinInfo> codeGroups() {
                return settings.groups(1, 100).stream().filter(group -> group.enabled() && group.bindEnabled())
                        .map(group -> new online.yudream.plugin.qqrobot.application.service.QqLinkService.JoinInfo(
                                group.displayName().isBlank() ? "服务器 QQ 群" : group.displayName(), group.shownNumber(), group.joinLink()))
                        .toList();
            }
        };
    }

    static void registerInteractions(PluginContext context, QqBotService qqBot) {
        // 当前宿主将成员退群发到 MESSAGE 通道；同时订阅 NATIVE，兼容后续宿主分类修正。
        context.onDispose(context.interactions().onMessage(
                new PluginInteractionFilter(java.util.Set.of("message_receive", "group_member_decrease", "group_member_increase"), null, null, null),
                qqBot::onEvent));
        context.onDispose(context.interactions().onNative(
                new PluginInteractionFilter(java.util.Set.of("friend_add", "group_request", "group_member_decrease", "group_member_increase"), null, null, null),
                qqBot::onEvent));
    }

    public BridgeHub bridge() {
        return bridge;
    }

    private static final class BridgeHandler implements PluginWsHandler {
        private final BridgeHub hub;

        private BridgeHandler(BridgeHub hub) {
            this.hub = hub;
        }

        @Override
        public void onOpen(PluginWsSession session, PluginWsHandshake handshake) {
            List<String> tokens = handshake.query().get("token");
            String token = tokens == null || tokens.isEmpty() ? "" : tokens.getFirst();
            String serverId = first(handshake.query(), "serverId");
            String serverName = first(handshake.query(), "serverName");
            hub.authenticateAndOpen(session, serverId, serverName, token);
        }

        @Override
        public void onText(PluginWsSession session, String payload) {
            hub.onText(session.id(), payload);
        }

        @Override
        public void onClose(PluginWsSession session, int statusCode, String reason) {
            hub.close(session.id());
        }

        @Override
        public void onError(PluginWsSession session, Throwable error) {
            hub.close(session.id());
        }

        private static String first(java.util.Map<String, List<String>> query, String key) {
            List<String> values = query.get(key);
            return values == null || values.isEmpty() ? "" : values.getFirst();
        }
    }
}
