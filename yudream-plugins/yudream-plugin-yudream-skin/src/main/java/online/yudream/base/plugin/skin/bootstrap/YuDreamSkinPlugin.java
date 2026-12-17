package online.yudream.base.plugin.skin.bootstrap;

import online.yudream.base.plugin.skin.application.service.OfficialBindService;
import online.yudream.base.plugin.skin.application.service.YuDreamSkinAppService;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.skin.infrastructure.repository.OfficialBindDocumentRepository;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;
import online.yudream.base.plugin.skin.infrastructure.service.YuDreamSkinMigrationService;
import online.yudream.base.plugin.skin.interfaces.controller.OfficialBindController;
import online.yudream.base.plugin.skin.interfaces.controller.YuDreamSkinAdminController;
import online.yudream.base.plugin.skin.interfaces.controller.YuDreamSkinPublicController;
import online.yudream.base.plugin.skin.interfaces.controller.YuDreamSkinUserController;
import online.yudream.base.plugin.skin.interfaces.http.YuDreamSkinHttpFacade;
import online.yudream.base.plugin.spi.annotation.PluginDashboardCard;
import online.yudream.base.plugin.spi.annotation.PluginCommand;
import online.yudream.base.plugin.spi.annotation.PluginFrontend;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginRoute;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageContent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

@PluginSpec(
        code = YuDreamSkinPlugin.CODE,
        name = "yudream-skin",
        version = "1.7.7",
        description = "基于 YuDream 插件运行时实现的 Minecraft 皮肤站，支持角色、材质、衣柜、CustomSkinAPI、Blessing Skin 数据迁移与正版账号绑定。"
)
@PluginPermissions({
        @PluginPermission(code = YuDreamSkinPlugin.VIEW_PERMISSION, name = "查看皮肤站", module = "平台插件", description = "查看皮肤站概览和公开材质"),
        @PluginPermission(code = YuDreamSkinPlugin.USER_PERMISSION, name = "使用皮肤站", module = "平台插件", description = "管理自己的角色、衣柜和材质"),
        @PluginPermission(code = YuDreamSkinPlugin.MANAGE_PERMISSION, name = "管理皮肤站", module = "平台插件", description = "管理皮肤插件设置、角色、材质和迁移任务")
})
@PluginDashboardCard(
        code = "current-player",
        title = "当前角色",
        description = "展示默认角色及已绑定的皮肤、披风信息。",
        icon = "i-ri:gamepad-line",
        category = "皮肤站",
        permission = YuDreamSkinPlugin.USER_PERMISSION,
        component = "yudream-skin/DashboardCurrentPlayerCard",
        actionPath = "/platform/plugins/yudream-skin/players",
        tone = "blue",
        defaultW = 4,
        defaultH = 3,
        minW = 3,
        minH = 2,
        sort = 10
)
@PluginDashboardCard(
        code = "skin-preview",
        title = "皮肤预览",
        description = "预览当前选中角色的皮肤与披风。",
        icon = "i-ri:t-shirt-2-line",
        category = "皮肤站",
        permission = YuDreamSkinPlugin.USER_PERMISSION,
        component = "yudream-skin/DashboardSkinPreviewCard",
        actionPath = "/platform/plugins/yudream-skin/players",
        tone = "cyan",
        defaultW = 4,
        defaultH = 3,
        minW = 3,
        minH = 3,
        sort = 20
)
@PluginDashboardCard(
        code = "skin-stats",
        title = "皮肤站统计",
        description = "展示皮肤站用户数、角色数、材质数与衣柜项数量。",
        icon = "i-ri:bar-chart-box-line",
        category = "皮肤站",
        permission = YuDreamSkinPlugin.VIEW_PERMISSION,
        component = "yudream-skin/DashboardStatsCard",
        actionPath = "/platform/plugins/yudream-skin/dashboard",
        tone = "purple",
        defaultW = 4,
        defaultH = 3,
        minW = 3,
        minH = 2,
        sort = 30
)
@PluginFrontend(
        moduleName = "yudreamSkin",
        menuTitle = "皮肤",
        menuIcon = "i-ri:t-shirt-2-line",
        menuSort = 19,
        styles = {"style.css"},
        routes = {
                @PluginRoute(
                        path = "/platform/plugins/yudream-skin/dashboard",
                        name = "platform-plugin-yudream-skin-dashboard",
                        title = "仪表盘",
                        icon = "i-ri:dashboard-3-line",
                        component = "yudream-skin/Dashboard",
                        permission = YuDreamSkinPlugin.VIEW_PERMISSION,
                        sort = 70
                ),
                @PluginRoute(
                        path = "/platform/plugins/yudream-skin/players",
                        name = "platform-plugin-yudream-skin-players",
                        title = "我的角色",
                        icon = "i-ri:gamepad-line",
                        component = "yudream-skin/Players",
                        permission = YuDreamSkinPlugin.USER_PERMISSION,
                        sort = 60
                ),
                @PluginRoute(
                        path = "/platform/plugins/yudream-skin/textures",
                        name = "platform-plugin-yudream-skin-textures",
                        title = "皮肤库",
                        icon = "i-ri:t-shirt-2-line",
                        component = "yudream-skin/Textures",
                        permission = YuDreamSkinPlugin.VIEW_PERMISSION,
                        sort = 50
                ),
                @PluginRoute(
                        path = "/platform/plugins/yudream-skin/closet",
                        name = "platform-plugin-yudream-skin-closet",
                        title = "我的衣柜",
                        icon = "i-ri:archive-drawer-line",
                        component = "yudream-skin/Closet",
                        permission = YuDreamSkinPlugin.USER_PERMISSION,
                        hideInMenu = true,
                        sort = 40
                ),
                @PluginRoute(
                        path = "/platform/plugins/yudream-skin/admin/settings",
                        name = "platform-plugin-yudream-skin-settings",
                        title = "插件设置",
                        icon = "i-ri:settings-3-line",
                        parentPath = "/platform/plugins/yudream-skin/admin",
                        parentTitle = "皮肤站管理",
                        parentIcon = "i-ri:settings-3-line",
                        parentSort = 10,
                        component = "yudream-skin/Settings",
                        permission = YuDreamSkinPlugin.MANAGE_PERMISSION,
                        sort = 30
                ),
                @PluginRoute(
                        path = "/platform/plugins/yudream-skin/admin/players",
                        name = "platform-plugin-yudream-skin-manage-players",
                        title = "角色管理",
                        icon = "i-ri:gamepad-line",
                        parentPath = "/platform/plugins/yudream-skin/admin",
                        parentTitle = "皮肤站管理",
                        parentIcon = "i-ri:settings-3-line",
                        parentSort = 10,
                        component = "yudream-skin/PlayerManagement",
                        permission = YuDreamSkinPlugin.MANAGE_PERMISSION,
                        sort = 20
                ),
                @PluginRoute(
                        path = "/platform/plugins/yudream-skin/admin/textures",
                        name = "platform-plugin-yudream-skin-manage-textures",
                        title = "材质管理",
                        icon = "i-ri:t-shirt-2-line",
                        parentPath = "/platform/plugins/yudream-skin/admin",
                        parentTitle = "皮肤站管理",
                        parentIcon = "i-ri:settings-3-line",
                        parentSort = 10,
                        component = "yudream-skin/TextureManagement",
                        permission = YuDreamSkinPlugin.MANAGE_PERMISSION,
                        sort = 20
                ),
                @PluginRoute(
                        path = "/platform/plugins/yudream-skin/admin/closet",
                        name = "platform-plugin-yudream-skin-manage-closet",
                        title = "衣柜管理",
                        icon = "i-ri:archive-drawer-line",
                        parentPath = "/platform/plugins/yudream-skin/admin",
                        parentTitle = "皮肤站管理",
                        parentIcon = "i-ri:settings-3-line",
                        parentSort = 10,
                        component = "yudream-skin/ClosetManagement",
                        permission = YuDreamSkinPlugin.MANAGE_PERMISSION,
                        sort = 10
                )
        }
)
public class YuDreamSkinPlugin implements YuDreamPlugin {

    public static final String CODE = "yudream-skin";
    public static final String VIEW_PERMISSION = "plugin:yudream-skin:view";
    public static final String USER_PERMISSION = "plugin:yudream-skin:user";
    public static final String MANAGE_PERMISSION = "plugin:yudream-skin:manage";
    static final String MINESKIN_KEY_SECRET = "mineskin:api-key";
    private volatile YuDreamSkinAppService appService;

    @Override
    public void onEnable(PluginContext context) {
        YuDreamSkinRepository repository = new YuDreamSkinRepository(context.documents(), context.files());
        appService = new YuDreamSkinAppService(
                repository,
                new YuDreamSkinMigrationService(repository, context.framework().users())
        );
        // 联合认证（可选 Soft 依赖）：离线 UUID 派生加入本站联合 issuerKeyId 命名空间
        // （YD 联合认证协议 v1 §1；union 未启用时退化为本站命名空间派生）。
        if (context.dependencyAvailable("yudream-union")) {
            try {
                appService.bindUnionIssuerKeySupplier(() -> context
                        .service("yudream-union", online.yudream.base.plugin.union.api.UnionFederationService.class)
                        .map(online.yudream.base.plugin.union.api.UnionFederationService::issuerKeyId)
                        .orElse(""));
            } catch (RuntimeException | LinkageError ignored) {
                // union 未实际启用：退化为本站命名空间派生
            }
        }
        // 角色名释放守卫：registration-provision 等插件在删除/改名前核对外部游戏登录（BUG-012）。
        appService.bindPlayerReleaseGuards(() -> context.extensions(
                online.yudream.base.plugin.skin.api.PluginSkinPlayerReleaseGuard.class));
        // 皮肤库登录开关：registration-provision 写 YGLogin user_profiles.skinId。
        appService.bindGameLogins(() -> context.extensions(
                online.yudream.base.plugin.skin.api.PluginSkinGameLogin.class));
        // 正版皮肤：登记了正版 UUID 的角色默认跟随正版皮肤（sessionserver 按需同步 + 定时核对，见 PremiumSkinResolver）
        online.yudream.base.plugin.skin.infrastructure.official.PremiumSkinResolver premiumSkins =
                new online.yudream.base.plugin.skin.infrastructure.official.PremiumSkinResolver(repository);
        appService.bindPremiumSkinResolver(premiumSkins);
        context.onDispose(premiumSkins::shutdown);
        // 游戏端签名材质：皮肤库 PNG 经 MineSkin 换成 Mojang 签名 textures，原版客户端也能看到（API Key 可选，存密钥库）
        java.util.function.Supplier<String> mineSkinKey = () -> {
            try {
                return context.secrets().get(MINESKIN_KEY_SECRET)
                        .map(bytes -> new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).orElse(null);
            } catch (RuntimeException unsupported) {
                return null;
            }
        };
        online.yudream.base.plugin.skin.infrastructure.mineskin.GameTextureSigner signer =
                new online.yudream.base.plugin.skin.infrastructure.mineskin.GameTextureSigner(repository,
                        new online.yudream.base.plugin.skin.infrastructure.mineskin.MineSkinClient(), mineSkinKey,
                        System::currentTimeMillis);
        appService.bindGameTextureSigner(signer, key -> {
            if (key.isBlank()) {
                context.secrets().delete(MINESKIN_KEY_SECRET);
            } else {
                context.secrets().put(MINESKIN_KEY_SECRET, key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        });
        repository.onSaved(player -> appService.enqueueGameTexture(player, true), texture -> {
            if ("skin".equalsIgnoreCase(texture.type())) {
                signer.enqueue(texture.hash(), texture.model(), false);
            }
        });
        signer.start();
        appService.bindPremiumNameLookup(new online.yudream.base.plugin.skin.infrastructure.official.MojangNameLookup());
        context.onDispose(signer::shutdown);
        context.exposeService(PluginSkinService.class, appService);
        YuDreamSkinHttpFacade http = new YuDreamSkinHttpFacade(appService, context.framework());
        context.registerHttpController(new YuDreamSkinPublicController(http));
        context.registerHttpController(new YuDreamSkinUserController(http));
        context.registerHttpController(new YuDreamSkinAdminController(http));
        // 正版绑定（Microsoft OAuth 所有权验证 + 自带续签；可选能力，未配置 Azure 应用时端点明确报错）
        OfficialBindDocumentRepository binds = new OfficialBindDocumentRepository(context.documents());
        java.util.function.Supplier<String> redirectOrigin = () -> {
            String configured = context.framework().setting("app.web-url")
                    .or(() -> context.framework().setting("app.base-url"))
                    .orElse("");
            return OfficialBindDocumentRepository.originOf(configured);
        };
        OfficialBindService officialBind = new OfficialBindService(binds, repository,
                context.secrets(), redirectOrigin);
        appService.bindOfficialBindService(officialBind);
        // 正版档案同步扩展：registration-provision（YGLogin premiumId / 改名）、account-identity（身份桥）。
        officialBind.bindProfileSyncs(() -> context.extensions(
                online.yudream.base.plugin.skin.api.PluginOfficialProfileSync.class));
        context.registerHttpController(new OfficialBindController(officialBind));
        // 微软账号登录：宿主第三方登录 provider（仅正版绑定启用且管理员开启登录后出现在登录页/启动器）。
        context.registerExtension(online.yudream.base.plugin.spi.system.auth.PluginExternalLoginProvider.class,
                new online.yudream.base.plugin.skin.application.service.MicrosoftExternalLoginProvider(officialBind));
        // 官方档案定时同步：玩家在官方侧改名/换肤后，无需等待下次启动器登录也会跟上。
        java.util.concurrent.ScheduledExecutorService officialSync = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "yudream-skin-official-sync");
            thread.setDaemon(true);
            return thread;
        });
        officialSync.scheduleWithFixedDelay(() -> {
            try {
                Map<String, Object> stats = officialBind.syncBoundProfiles(200);
                if (((Number) stats.get("failed")).intValue() > 0) {
                    System.getLogger(YuDreamSkinPlugin.class.getName()).log(System.Logger.Level.WARNING,
                            "Official profile sync completed with failures: {0}", stats);
                }
            } catch (RuntimeException failure) {
                // Do not log upstream response bodies, which may contain credentials.
                System.getLogger(YuDreamSkinPlugin.class.getName()).log(System.Logger.Level.WARNING,
                        "Official profile sync failed ({0}); next scheduled run will retry",
                        failure.getClass().getSimpleName());
            }
        }, 5, 360, java.util.concurrent.TimeUnit.MINUTES);
        // 正版皮肤定时核对：每小时处理超过 6 小时未核对的正版角色（每轮至多 150 个，间隔 400ms 防限流）
        officialSync.scheduleWithFixedDelay(() -> {
            try {
                Map<String, Object> stats = premiumSkins.refreshStale(150,
                        online.yudream.base.plugin.skin.infrastructure.official.PremiumSkinResolver.SCHEDULED_STALE_MS);
                if (((Number) stats.get("failed")).intValue() > 0) {
                    System.getLogger(YuDreamSkinPlugin.class.getName()).log(System.Logger.Level.WARNING,
                            "Premium skin refresh completed with failures: {0}", stats);
                }
            } catch (RuntimeException failure) {
                System.getLogger(YuDreamSkinPlugin.class.getName()).log(System.Logger.Level.WARNING,
                        "Premium skin refresh failed ({0}); next run will retry", failure.getClass().getSimpleName());
            }
        }, 3, 60, java.util.concurrent.TimeUnit.MINUTES);
        // 签名材质巡检：启动 1 分钟后、此后每 30 分钟把各角色当前所选皮肤库材质补进队列（已转换的跳过）
        officialSync.scheduleWithFixedDelay(() -> {
            try {
                appService.enqueueAllGameTextures();
            } catch (RuntimeException failure) {
                System.getLogger(YuDreamSkinPlugin.class.getName()).log(System.Logger.Level.WARNING,
                        "Game texture sweep failed ({0})", failure.getClass().getSimpleName());
            }
        }, 1, 30, java.util.concurrent.TimeUnit.MINUTES);
        context.onDispose(officialSync::shutdownNow);
    }

    @PluginCommand(code = "yudream-skin.my-skin", command = "我的皮肤", name = "查询当前角色皮肤", description = "查询当前绑定账号默认角色的皮肤和披风")
    public void mySkin(PluginCommandContext command, PluginContext context) {
        if (command.userId() == null) { reply(command, context, "当前机器人账号尚未绑定系统账号，请先完成绑定。"); return; }
        var player = appService.defaultPlayer(String.valueOf(command.userId())).orElse(null);
        if (player == null) { reply(command, context, "你尚未设置默认 Minecraft 角色。"); return; }
        List<PluginMessageContent> contents = new ArrayList<>();
        contents.add(textContent("当前角色：" + player.name()
                + "\n皮肤：" + (player.skinHash() == null ? "未设置" : "见下方图片")
                + "\n披风：" + (player.capeHash() == null ? "未设置" : "见下方图片"), command));
        addTextureImage(contents, player.skinHash(), "皮肤", command);
        addTextureImage(contents, player.capeHash(), "披风", command);
        sendSequentially(command, context, contents);
    }

    private void reply(PluginCommandContext command, PluginContext context, String text) {
        sendSequentially(command, context, List.of(textContent(text, command)));
    }

    private void addTextureImage(List<PluginMessageContent> contents, String hash, String label,
                                 PluginCommandContext command) {
        if (hash == null || hash.isBlank()) {
            return;
        }
        PluginStoredFile file = appService.readTexture(hash).orElse(null);
        if (file == null) {
            contents.add(textContent(label + "材质文件不存在", command));
            return;
        }
        try (InputStream input = file.inputStream()) {
            String imageUri = "base64://" + Base64.getEncoder().encodeToString(input.readAllBytes());
            contents.add(new PluginMessageContent(PluginMessageContent.Type.IMAGE, imageUri, null, replyReferrer(command)));
        } catch (IOException exception) {
            contents.add(textContent(label + "材质读取失败", command));
        }
    }

    private PluginMessageContent textContent(String text, PluginCommandContext command) {
        return new PluginMessageContent(PluginMessageContent.Type.TEXT, text, null, replyReferrer(command));
    }

    /** 官方被动回复必须原样回传会话上下文：message_scene 决定回复端点（C2C 事件的 channelId 是用户 openid），msg_id/event_id/interaction_id 是被动回复凭证。 */
    private static Map<String, Object> replyReferrer(PluginCommandContext command) {
        Map<String, Object> referrer = new LinkedHashMap<>();
        if (command.event().nativeData() instanceof Map<?, ?> payload) {
            copyReplyField(referrer, payload, "message_scene");
            copyReplyField(referrer, payload, "msg_id");
            copyReplyField(referrer, payload, "message_id");
            copyReplyField(referrer, payload, "event_id");
            copyReplyField(referrer, payload, "interaction_id");
        }
        String messageId = command.event().messageId();
        if (!referrer.containsKey("message_id") && messageId != null && !messageId.isBlank()) {
            referrer.put("message_id", messageId);
        }
        return referrer;
    }

    private static void copyReplyField(Map<String, Object> target, Map<?, ?> source, String key) {
        Object value = source.get(key);
        if (value != null && !String.valueOf(value).isBlank()) {
            target.putIfAbsent(key, String.valueOf(value));
        }
    }

    private void sendSequentially(PluginCommandContext command, PluginContext context,
                                  List<PluginMessageContent> contents) {
        if (command.event().channelId() == null || command.event().channelId().isBlank()) return;
        CompletionStage<?> delivery = CompletableFuture.completedFuture(null);
        for (PluginMessageContent content : contents) {
            delivery = delivery.thenCompose(ignored -> context.framework().messaging().send(
                    new PluginMessageRequest(command.event().connectionId(), command.event().platform(),
                            command.event().selfId(), command.event().channelId(), content)));
        }
    }
}
