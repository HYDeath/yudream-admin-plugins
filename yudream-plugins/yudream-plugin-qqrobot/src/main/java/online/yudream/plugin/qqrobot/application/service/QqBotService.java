package online.yudream.plugin.qqrobot.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageContent;
import online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingService;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.plugin.qqrobot.bridge.BridgeHub;
import online.yudream.plugin.qqrobot.domain.BindSettings;
import online.yudream.plugin.qqrobot.domain.CommandSettings;
import online.yudream.plugin.qqrobot.domain.QqBotSettings;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * QQ 官方机器人事件处理。
 *
 * <p>官方 Webhook 推送的事件与其它网关不同：好友添加是 {@code FRIEND_ADD}
 * （intent {@code GROUP_AND_C2C_EVENT}，1&lt;&lt;25），字段为
 * {@code openid / timestamp / scene / scene_param / author.union_openid}；
 * 群添加是 {@code GROUP_ADD_ROBOT}；私聊消息是 {@code C2C_MESSAGE_CREATE}，
 * 群里 @机器人 是 {@code GROUP_AT_MESSAGE_CREATE}。</p>
 *
 * <p>指令本身不写死：触发词来自「指令设置」，前缀可选，{@code /} 始终接受。
 * 容器类指令（背包/末影箱/潜影盒）向服务端要图后直接回图片消息。</p>
 */
public class QqBotService {
    private static final String FRIEND_ADD = "FRIEND_ADD";
    private static final String C2C_MESSAGE_CREATE = "C2C_MESSAGE_CREATE";
    private static final String GROUP_AT_MESSAGE_CREATE = "GROUP_AT_MESSAGE_CREATE";
    private static final String GROUP_ADD_ROBOT = "GROUP_ADD_ROBOT";
    /** 服务端渲染背包的等待上限；超时回一句提示而不是让用户一直等。 */
    private static final long RENDER_TIMEOUT_SECONDS = 25;

    private final SettingsService settings;
    private final BindCodeService codes;
    private final NoticeService notices;
    private final TemplateService templates;
    private final SecretReader secrets;
    private final QqApiClient api;
    private final BindingService bindings;
    private final RegistrationReviewIntegration registration;
    private BridgeHub bridge;
    /** 出站统一走宿主消息端口；未接入（单测）时为空。 */
    private PluginMessagingService messaging;
    /** 群组策略与群名片同步；单测/旧构造路径可为空。 */
    private GroupService groups;
    private WebsiteGameBinding websiteBinding;
    private QqLinkService links;
    private QqWitness witness;
    private volatile long triggersSharedAt;
    private GroupLeaveService leaves;
    private GroupMembershipCheck membership;
    private java.util.function.BiFunction<String, String, List<online.yudream.plugin.qqrobot.bridge.BridgeHub.KickDispatch>> kicker;
    /** YGLogin 按「已退出服务器 QQ 群」识别并断开整个连接，而不是送回大厅；改动时两边一起改。 */
    static final String LEFT_GROUP_KICK = "你已退出服务器 QQ 群，主号和小号都不能进服。重新加入 QQ 群后即可进服。";

    /** 群身份关联、退群等待；membership 可为空（未安装 registration-provision）。 */
    public void attachGroupLink(QqLinkService links, GroupLeaveService leaves, GroupMembershipCheck membership) {
        this.links = links;
        this.leaves = leaves;
        this.membership = membership;
    }

    /** 退群踢出用：在所有上报该角色在线的服务器上踢出。 */
    public void attachKicker(java.util.function.BiFunction<String, String, List<online.yudream.plugin.qqrobot.bridge.BridgeHub.KickDispatch>> value) {
        kicker = value;
    }

    public void attachWebsiteBinding(WebsiteGameBinding value) {
        websiteBinding = value;
    }
	private online.yudream.base.plugin.spi.system.user.PluginUserService users;
	private online.yudream.base.plugin.spi.system.user.PluginQqBindingService siteCodes;

	public void attachSiteBindings(online.yudream.base.plugin.spi.system.user.PluginUserService users,
			online.yudream.base.plugin.spi.system.user.PluginQqBindingService siteCodes) {
		this.users = users;
		this.siteCodes = siteCodes;
	}
    private final Map<String, Choice> choices = new java.util.concurrent.ConcurrentHashMap<>();
    private record Choice(String action, List<String> options, String player, int index, long expiresAt) { }

    private static String choicePrompt(Choice choice) {
        StringBuilder text = new StringBuilder(choice.player().isBlank()
                ? "检测到你绑定了多个游戏账号，请选择要查询的账号：" : "请选择要打开的潜影盒：");
        for (int index = 0; index < choice.options().size(); index++) text.append("\n").append(index + 1).append(". ").append(choice.options().get(index));
        return text.append("\n").append(choice.options().size() + 1).append(". 取消\n请在 2 分钟内回复序号。").toString();
    }

    public QqBotService(SettingsService settings, BindCodeService codes, NoticeService notices,
                        TemplateService templates) {
        this(settings, codes, notices, templates, null, name -> Optional.empty(), new QqApiClient());
    }

    public QqBotService(SettingsService settings, BindCodeService codes, NoticeService notices,
                        TemplateService templates, SecretReader secrets, QqApiClient api) {
        this(settings, codes, notices, templates, null, secrets, api);
    }

    public QqBotService(SettingsService settings, BindCodeService codes, NoticeService notices,
                        TemplateService templates, BindingService bindings,
                        SecretReader secrets, QqApiClient api) {
        this(settings, codes, notices, templates, bindings, secrets, api, null);
    }

    public QqBotService(SettingsService settings, BindCodeService codes, NoticeService notices,
                        TemplateService templates, BindingService bindings,
                        SecretReader secrets, QqApiClient api,
                        RegistrationReviewIntegration registration) {
        this.settings = settings;
        this.codes = codes;
        this.notices = notices;
        this.templates = templates;
        this.bindings = bindings;
        this.secrets = secrets == null ? name -> Optional.empty() : secrets;
        this.api = api == null ? new QqApiClient() : api;
        this.registration = registration;
    }

    /** 桥接中枢在插件启动时注入；为 null 时容器指令只回文字提示（便于单测）。 */
    public void attachBridge(BridgeHub bridge) {
        this.bridge = bridge;
    }

    /** 宿主消息端口：入站事件与出站回复都用它，插件不再自建 Webhook / HTTP 客户端。 */
    public void attachMessaging(PluginMessagingService messaging) {
        this.messaging = messaging;
    }

    public void attachGroups(GroupService groups) {
        this.groups = groups;
    }

    /**
     * 宿主分发的消息事件入口。
     *
     * <p>与官方 Webhook 的 JSON 不同，这里拿到的是归一化后的 {@link PluginEvent}：
     * {@code type=message_receive} 表示私聊或群聊消息，{@code userId} 是 QQ 号/openid，
     * {@code channelId} 是群 ID（私聊为空）。回复走 {@code messaging().send(...)}，
     * 由宿主按 Milky / 官方协议降级。</p>
     */
    public void onEvent(PluginEvent event) {
        if (!recognizeFirst(event)) process(event);
    }

    /**
     * 不 @ 机器人、直接发指令的群友，宿主不会先认人：在单独的线程里等旁证，认出或超时后再照常处理。
     *
     * @return true 表示稍后会处理这条消息
     */
    private boolean recognizeFirst(PluginEvent event) {
        if (event == null || witness == null || links == null || !"message_receive".equals(event.type())
                || !settings.botSettings().enabled()) return false;
        try {
            shareTriggers();
            var member = groupIdentity(event);
            if (member == null || BotMention.mentioned(event) || !QqLinkService.candidates(event.content()).isEmpty()
                    || !settings.group(groupIdOf(event)).enabled()
                    || new CommandMatcher(settings.commandSettings()).match(event.content(), "group") == null
                    || !links.recognizable(member)) return false;
        } catch (RuntimeException error) {
            unrecognizedFailed(error);
            return false;
        }
        Thread.startVirtualThread(() -> {
            try {
                onUnrecognized(event);
            } catch (RuntimeException error) {
                unrecognizedFailed(error);
            }
            process(event);
        });
        return true;
    }

    private static void unrecognizedFailed(RuntimeException error) {
        System.getLogger("qqrobot").log(System.Logger.Level.WARNING, "群成员认人未完成: {0}", error.getClass().getSimpleName());
    }

    /** 旁证程序只记 @ 机器人的消息和指令，触发词由这里给它，每分钟最多核对一次。 */
    private void shareTriggers() {
        long now = System.currentTimeMillis();
        if (witness == null || now - triggersSharedAt < 60_000) return;
        triggersSharedAt = now;
        witness.share(settings.commandSettings().normalized().commands().stream()
                .filter(command -> command.enabled() && command.supports("group"))
                .flatMap(command -> command.triggers().stream()).toList());
    }

    private void process(PluginEvent event) {
        if (event == null) {
            return;
        }
        QqBotSettings bot = settings.botSettings();
        if (!bot.enabled()) {
            return;
        }
        String type = event.type() == null ? "" : event.type();
        if (!"message_receive".equals(type) && !"friend_add".equals(type)
                && !"group_request".equals(type) && !"group_member_increase".equals(type) && !"group_member_decrease".equals(type)) {
            return;
        }
        if ("group_member_increase".equals(type)) {
            seenInGroup(groupIdentity(event), event, "rejoined");
            if (groups != null) groups.welcome(event);
            return;
        }
        if ("group_member_decrease".equals(type)) {
            handleMemberLeave(event);
            return;
        }
        PluginMessagingIdentity member = "message_receive".equals(type) ? groupIdentity(event) : null;
        seenInGroup(member, event, "spoke");
        // 带数字的可能是在发验证码，留给下面处理
        if (member != null && links != null && QqLinkService.candidates(event.content()).isEmpty()) {
            links.recognize(member, nicknameOf(event), UnionProbeService.unionOf(event), timeOf(event));
        }
        if (messaging == null) {
            return;
        }
        // 「QQ 群 QQ 绑定」插件管的是系统账号绑定（绑定 + 六位码），
        // 本插件管的是 QQ ↔ 游戏角色。宿主已把消息路由给前者时不要再回一遍。
        if (event.command() != null && event.command().startsWith("qq-binding.")) {
            return;
        }
        if ("friend_add".equals(type)) {
            if (bot.replyToFriendAdd() && !bot.friendAddMessage().isBlank()) {
                send(event, new PluginMessageContent(PluginMessageContent.Type.TEXT,
                        bot.friendAddMessage(), null, referrer(event)));
            }
            return;
        }
        if ("group_request".equals(type)) {
            // GROUP_ADD_ROBOT 表示机器人刚被加入群；GROUP_JOIN_REQUEST 表示普通成员申请入群。
            // 后者由 qqbot-automation 负责审核，不能把“机器人已加入本群”误发到群里。
            if (robotAddedToGroup(event) && bot.replyToGroupAdd() && !bot.groupAddMessage().isBlank()
                    && event.channelId() != null) {
                send(event, new PluginMessageContent(PluginMessageContent.Type.TEXT,
                        bot.groupAddMessage(), null, referrer(event)));
            }
            return;
        }
        String content = event.content() == null ? "" : event.content().trim();
        if (content.isBlank()) {
            return;
        }
		String channel = groupIdOf(event);
		String scope = channel.isBlank() ? "private" : "group";
		// 官方私聊的 channelId 也可能是用户 OpenID，须优先按消息场景判断。
		String platform = referrerProtocol(event);
		PluginMessagingIdentity identity = identityOf(event);
		if (identity == null) return;
        if ("group".equals(scope) && groups != null) {
            groups.syncCard(event.connectionId(), channel, event.userId(), currentCard(event), memberData(event),
                    bindings, false);
        }
        // 官网验证码：@ 机器人或带「绑定」时才识别，且除验证码外没有别的内容；其余继续按普通消息处理。
        if (member != null && links != null) {
            var linked = links.onGroupMessage(member, nicknameOf(event), content, timeOf(event), BotMention.mentioned(event));
            if (linked.isPresent()) {
                replyLinked(event, member, linked.get());
                return;
            }
        }
        Result reply = message(content, event.userId(), scope, platform, channel, identity);
        if (reply == null || (reply.text().isBlank() && !reply.hasImage())) {
            if (bridge != null && "group".equals(scope) && (event.command() == null || event.command().isBlank())
                    && !content.matches("\\d{6}") && bridge.pendingCode(content).isEmpty()
                    && (registration == null || registration.groupGate(identity).isEmpty())) {
                String sender = currentCard(event);
                bridge.relayFromGroup(channel, event.connectionId(), sender.isBlank() ? "群成员" : sender, content);
            }
            return;
        }
        if (reply.hasImage()) {
            send(event, new PluginMessageContent(PluginMessageContent.Type.IMAGE,
                    "base64://" + Base64.getEncoder().encodeToString(reply.image()), null, referrer(event)));
        } else {
            send(event, new PluginMessageContent(PluginMessageContent.Type.TEXT, reply.text(), null,
                    referrer(event)));
        }
    }

    /** 出站请求原样回传事件会话：官方被动回复依赖 message_scene / msg_id。 */
    private void send(PluginEvent event, PluginMessageContent content) {
        String channel = event.channelId() == null ? "" : event.channelId();
        String platform = event.platform() == null ? "qq" : event.platform();
        messaging.send(new PluginMessageRequest(event.connectionId(), platform, event.userId(), channel, content))
                .exceptionally(error -> {
                    notices.publish("warning", "QQ机器人 回复失败",
                            error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
                    return null;
                });
    }

    /**
     * 官方被动回复必须带 message_scene 与消息 ID；Milky 忽略多余字段。
     * 事件里的 {@code nativeData} 是宿主保留的原始载荷。
     */
    private static Map<String, Object> referrer(PluginEvent event) {
        Map<String, Object> referrer = new LinkedHashMap<>();
        if (event.nativeData() instanceof Map<?, ?> data) {
            copy(referrer, data, "message_scene");
            copy(referrer, data, "msg_id");
            copy(referrer, data, "message_id");
            copy(referrer, data, "event_id");
            copy(referrer, data, "interaction_id");
        }
        if (event.messageId() != null && !event.messageId().isBlank()) {
            referrer.putIfAbsent("message_id", event.messageId());
        }
        return referrer;
    }

    private static String referrerProtocol(PluginEvent event) {
        if (event != null && event.referrer() != null) {
            Object protocol = event.referrer().get("protocol");
            if (protocol != null && !String.valueOf(protocol).isBlank()) {
                return String.valueOf(protocol);
            }
        }
        return event == null || event.platform() == null || event.platform().isBlank()
                ? "official" : event.platform();
    }

    private static boolean robotAddedToGroup(PluginEvent event) {
        if (event == null) {
            return false;
        }
        String nativeType = event.nativeType();
        if (nativeType == null && event.nativeData() instanceof Map<?, ?> data) {
            Object value = data.get("native_type");
            nativeType = value == null ? null : String.valueOf(value);
        }
        return "GROUP_ADD_ROBOT".equalsIgnoreCase(nativeType)
                || "group_add_robot".equalsIgnoreCase(nativeType);
    }

    private static void copy(Map<String, Object> target, Map<?, ?> source, String key) {
        Object value = source.get(key);
        if (value != null && !String.valueOf(value).isBlank()) {
            target.putIfAbsent(key, String.valueOf(value));
        }
    }

    /**
     * 处理一条 Webhook 事件，返回要回给 QQ 的纯文本（无回复时返回空串）。
     *
     * @param event 官方事件体，{@code t} 字段是事件类型
     */
    public Map<String, Object> handle(JsonNode event) {
        String type = event.path("t").asText(event.path("event").asText(""));
        // 官方回调把事件体放在 d 下（{"t":"C2C_MESSAGE_CREATE","d":{...}}），宿主事件与单测
        // 则直接把字段摊平在顶层。统一成「字段节点」再取内容，否则真实回调里 content/openid
        // 全是空串，所有指令都会静默丢弃。
        JsonNode data = event.path("d").isObject() ? event.path("d") : event;
        String openid = openid(event);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("event", type);
        result.put("openid", openid);
        QqBotSettings bot = settings.botSettings();
        if (!bot.enabled()) {
            result.put("ignored", "机器人未启用");
            result.put("reply", "");
            return result;
        }
        BindSettings bind = settings.bindSettings();
        switch (type) {
            case FRIEND_ADD -> {
                // 好友添加：告知绑定方式，并把当前可用前缀带出去，避免用户记错关键字。
                String prefix = bind.commonPrefix().isBlank() ? "" : "（前缀 " + bind.commonPrefix() + "）";
                String keyword = settings.commandSettings().command(CommandSettings.ACTION_BIND).label();
                String reply = bot.replyToFriendAdd() ? bot.friendAddMessage() : "";
                if (bot.replyToFriendAdd() && reply.isBlank()) {
                    reply = "欢迎添加机器人" + prefix + "。进入服务器时会被拦下并显示验证码，"
                            + "把验证码发到这里即可完成绑定。";
                }
                result.put("reply", reply);
                result.put("scene", data.path("scene").asInt(0));
                if (!reply.isBlank() && !openid.isBlank()) {
                    result.put("delivered", deliverFriendEvent(bot, openid, reply, data.path("id").asText(""))
                            .toView());
                }
                notices.publish("info", "QQ 好友接入", "openid " + mask(openid) + " 添加了机器人。");
            }
            case GROUP_ADD_ROBOT -> {
                String reply = bot.replyToGroupAdd() ? bot.groupAddMessage() : "";
                String groupOpenid = data.path("group_openid").asText("");
                result.put("reply", reply);
                if (!reply.isBlank() && !groupOpenid.isBlank()) {
                    result.put("delivered", deliverGroupEvent(bot, groupOpenid, reply, data.path("id").asText(""))
                            .toView());
                }
                notices.publish("info", "QQ 群接入", "群 " + groupOpenid + " 添加了机器人。");
            }
            case C2C_MESSAGE_CREATE -> {
                Result reply = message(data, bind, openid, "private", "official", "");
                publish(result, reply, bot, openid, "", data.path("id").asText(""));
            }
            case GROUP_AT_MESSAGE_CREATE -> {
                String groupOpenid = data.path("group_openid").asText("");
                Result reply = message(data, bind, openid, "group", "official", groupOpenid);
                publish(result, reply, bot, openid, groupOpenid, data.path("id").asText(""));
            }
            default -> result.put("reply", "");
        }
        return result;
    }

    private void publish(Map<String, Object> result, Result reply, QqBotSettings bot,
                         String openid, String groupOpenid, String msgId) {
        result.put("reply", reply.text());
        boolean group = groupOpenid != null && !groupOpenid.isBlank();
        if (reply.hasImage()) {
            QqApiClient.Result delivered = group
                    ? deliverGroupImage(bot, groupOpenid, reply.image(), msgId)
                    : deliverImage(bot, openid, reply.image(), msgId);
            result.put("delivered", delivered.toView());
        } else if (!reply.text().isBlank()) {
            QqApiClient.Result delivered = group
                    ? deliverGroup(bot, groupOpenid, reply.text(), msgId)
                    : deliver(bot, openid, reply.text(), msgId);
            result.put("delivered", delivered.toView());
        }
    }

    /** 被动回复：带 msg_id 走官方接口；失败只体现在返回值里，不影响事件本身。 */
    private QqApiClient.Result deliver(QqBotSettings bot, String openid, String reply, String msgId) {
        String secret = secrets.read(bot.appSecretRef()).orElse("");
        if (secret.isBlank()) {
            return new QqApiClient.Result(false, 0, "", "未配置 AppSecret", "");
        }
        return api.sendC2c(bot.appId(), secret, bot.apiBase(), openid, reply, msgId);
    }

    private QqApiClient.Result deliverGroup(QqBotSettings bot, String groupOpenid, String reply, String msgId) {
        String secret = secrets.read(bot.appSecretRef()).orElse("");
        if (secret.isBlank()) {
            return new QqApiClient.Result(false, 0, "", "未配置 AppSecret", "");
        }
        return api.sendGroup(bot.appId(), secret, bot.apiBase(), groupOpenid, reply, msgId);
    }

    private QqApiClient.Result deliverFriendEvent(QqBotSettings bot, String openid, String reply, String eventId) {
        String secret = secrets.read(bot.appSecretRef()).orElse("");
        if (secret.isBlank()) {
            return new QqApiClient.Result(false, 0, "", "未配置 AppSecret", "");
        }
        return api.sendC2cEvent(bot.appId(), secret, bot.apiBase(), openid, reply, eventId);
    }

    private QqApiClient.Result deliverGroupEvent(QqBotSettings bot, String groupOpenid,
                                                 String reply, String eventId) {
        String secret = secrets.read(bot.appSecretRef()).orElse("");
        if (secret.isBlank()) {
            return new QqApiClient.Result(false, 0, "", "未配置 AppSecret", "");
        }
        return api.sendGroupEvent(bot.appId(), secret, bot.apiBase(), groupOpenid, reply, eventId);
    }

    private QqApiClient.Result deliverImage(QqBotSettings bot, String openid, byte[] png, String msgId) {
        String secret = secrets.read(bot.appSecretRef()).orElse("");
        if (secret.isBlank()) {
            return new QqApiClient.Result(false, 0, "", "未配置 AppSecret", "");
        }
        return api.sendC2cImage(bot.appId(), secret, bot.apiBase(), openid, png, msgId);
    }

    private QqApiClient.Result deliverGroupImage(QqBotSettings bot, String groupOpenid,
                                                 byte[] png, String msgId) {
        String secret = secrets.read(bot.appSecretRef()).orElse("");
        if (secret.isBlank()) {
            return new QqApiClient.Result(false, 0, "", "未配置 AppSecret", "");
        }
        return api.sendGroupImage(bot.appId(), secret, bot.apiBase(), groupOpenid, png, msgId);
    }

    private String message(JsonNode event, BindSettings bind, String openid) {
        return message(event, bind, openid, "private").text();
    }

    /**
     * 统一指令入口：绑定走绑定服务，容器类指令向服务端要图，其余按触发词回提示。
     * 没有命中任何指令时返回空，绝不刷屏。
     */
    private Result message(JsonNode event, BindSettings bind, String openid, String scope) {
        return message(event, bind, openid, scope, "official", "");
    }

    private Result message(JsonNode event, BindSettings bind, String openid, String scope,
                           String platform, String groupId) {
        String content = event.path("content").asText("").trim();
        if (content.isBlank()) {
            return Result.empty();
        }
        return message(content, openid, scope, platform, groupId);
    }

    /** 归一化消息入口：宿主事件和官方 Webhook 都走这里，指令触发词完全一致。 */
    private Result message(String content, String openid, String scope) {
        return message(content, openid, scope, "official", "");
    }

    private Result message(String content, String openid, String scope,
                           String platform, String groupId) {
        return message(content, openid, scope, platform, groupId, null);
    }

    private Result message(String content, String openid, String scope,
                           String platform, String groupId, PluginMessagingIdentity identity) {
		if (openid == null || openid.isBlank()) return Result.empty();
		if (identity == null) {
			identity = new PluginMessagingIdentity(platform,
					"official".equalsIgnoreCase(platform) ? (groupId == null || groupId.isBlank() ? "user_openid" : "member_openid") : "qq",
					openid, settings.botSettings().appId(), groupId, "");
		}
        CommandSettings commands = settings.commandSettings();
        if ("group".equals(scope) && !settings.group(groupId).enabled()) return Result.empty();
        if (content.equals("添加小号") || content.startsWith("添加小号 ")) {
            if (!active(commands, CommandSettings.ACTION_BIND, scope)) return Result.empty();
            return addWebsiteProfile(content.substring("添加小号".length()).strip(), identity, scope, groupId);
        }
        String choiceKey = (identity == null ? platform : identity.connectionId()) + ":" + scope + ":" + groupId + ":" + openid;
        Choice previous = choices.get(choiceKey);
        long now = System.currentTimeMillis();
        choices.entrySet().removeIf(entry -> entry.getValue().expiresAt() < now);
        if (previous != null && (content.matches("[0-9]{1,3}") || "取消".equals(content))) {
            if (previous.expiresAt() < now) return Result.text("选择已过期，请重新发送查询指令。");
            int selected = "取消".equals(content) ? previous.options().size() + 1 : Integer.parseInt(content);
            if (selected == previous.options().size() + 1) { choices.remove(choiceKey, previous); return Result.text("已取消查询。"); }
            if (selected < 1 || selected > previous.options().size()) return Result.text(choicePrompt(previous));
            if (!choices.remove(choiceKey, previous)) return Result.empty();
            String player = previous.player().isBlank() ? previous.options().get(selected - 1) : previous.player();
            int index = previous.player().isBlank() ? previous.index() : selected;
            content = commands.command(previous.action()).label() + " " + player + (index > 0 ? " " + index : "");
        }
        CommandMatcher.Match match = new CommandMatcher(commands).match(content, scope);
        if (match == null) {
            String action = content.matches("\\d{6}") && !"group".equals(scope) ? CommandSettings.ACTION_SITE_BIND : CommandSettings.ACTION_BIND;
            if (!settings.bindSettings().noKeywordMode() || !active(commands, action, scope)) return Result.empty();
            // 没有命中任何指令时，仍要把「服务端发下来、玩家贴到群里」的验证码兑掉。
            // 这是进服拦截的主路径：玩家被挡在门外，看到的就是这串码。
            Result redeemed = redeemBindCode(content, openid, scope, groupId, identity);
            if (redeemed != null) {
                return redeemed;
            }
            return Result.empty();
        }
        // 群里带 6 位数字的绑定类消息：不是有效的官网码（已先行匹配）也不是待兑换的游戏码时，不回应。
        if ("group".equals(scope) && (CommandSettings.ACTION_SITE_BIND.equals(match.action()) || CommandSettings.ACTION_BIND.equals(match.action()))
                && !match.args().startsWith("玩家 ") && !QqLinkService.candidates(match.args()).isEmpty()
                && (bridge == null || bridge.pendingCode(match.args().trim()).isEmpty())) {
            return Result.empty();
        }
        if (CommandSettings.ACTION_SITE_BIND.equals(match.action())) {
            return match.args().matches("\\d{6}") ? redeemBindCode(match.args(), openid, scope, groupId, identity)
                    : Result.text(match.command().replyHint());
        }
        // 「绑定 <码>」与直接发码等价；两种写法都接受，玩家不用记格式。
        if (CommandSettings.ACTION_BIND.equals(match.action())) {
            if (match.args().matches("\\d{6}") && !"group".equals(scope) && !active(commands, CommandSettings.ACTION_SITE_BIND, scope))
                return Result.text("此处未开启站点身份绑定。");
            Result redeemed = redeemBindCode(match.args(), openid, scope, groupId, identity);
            if (redeemed != null) {
                return redeemed;
            }
        }
        if ("group".equals(scope) && groupId != null && !groupId.isBlank()) {
            var group = settings.group(groupId);
            if (!group.enabled()) return Result.empty();
            if (CommandSettings.ACTION_PASSWORD.equals(match.action()) && !group.passwordEnabled())
                return Result.text("该群不提供密码服务，请前往账号服务群操作。");
            if ((CommandSettings.ACTION_BIND.equals(match.action()) || CommandSettings.ACTION_UNBIND.equals(match.action()))
                    && !group.bindEnabled()) return Result.text("该群不提供账号绑定服务，请到账号服务群操作。");
            if (List.of(CommandSettings.ACTION_MY_BINDINGS, CommandSettings.ACTION_LOOKUP_BINDING,
                    CommandSettings.ACTION_INVENTORY, CommandSettings.ACTION_ENDER_CHEST,
                    CommandSettings.ACTION_SHULKER, CommandSettings.ACTION_PLAYER, CommandSettings.ACTION_ONLINE, "performance", "statistics").contains(match.action())
                    && !group.queryEnabled()) return Result.text("该群未开启游戏查询，请到游戏交流群查询。");
        }
        if (!CommandSettings.ACTION_REGISTRATION.equals(match.action())
				&& !CommandSettings.ACTION_UNBIND.equals(match.action())
                && "group".equals(scope) && registration != null) {
            Optional<String> gate = identity == null
                    ? registration.groupGate(platform, openid, groupId)
                    : registration.groupGate(identity);
            if (gate.isPresent()) {
                return Result.text(gate.get());
            }
        }
        return switch (match.action()) {
            case CommandSettings.ACTION_MY_BINDINGS -> {
                if (bindings == null) yield Result.text("绑定服务暂不可用。");
                try {
                    var players = ownRoles(identity).stream().map(BindingService.OwnRole::name).toList();
                    yield Result.text(players.isEmpty() ? "当前消息身份没有游戏绑定。\n" + unknownPlayer(identity) : "我的绑定：" + String.join("、", players));
                } catch (QqRobotException exception) {
                    yield Result.text(exception.getMessage());
                }
            }
            case CommandSettings.ACTION_LOOKUP_BINDING -> {
                if (!match.args().matches("[\\p{L}\\p{N}_]{1,16}")) yield Result.text(match.command().replyHint());
                if (bindings == null) yield Result.text("绑定服务暂不可用。");
                var record = bindings.findByPlayer(match.args());
                yield Result.text(record.map(binding -> "角色「" + binding.playerName() + "」已绑定。")
                        .orElse(websiteBinding != null && websiteBinding.registeredRole(match.args())
                                ? "角色「" + match.args() + "」已在官网登记。" : "未找到该角色的绑定记录。"));
            }
			case CommandSettings.ACTION_BIND -> bind(openid, groupId, identity.connectionId(),
					match.args(), commands, identity.protocol());
			case CommandSettings.ACTION_UNBIND -> unbind(identity, match.args(), commands);
            case CommandSettings.ACTION_INVENTORY, CommandSettings.ACTION_ENDER_CHEST,
                    CommandSettings.ACTION_SHULKER -> container(match, openid, identity, choiceKey);
            case CommandSettings.ACTION_REGISTRATION -> registration(identity == null
                    ? null : identity);
            case CommandSettings.ACTION_ONLINE -> templateImage(EasyBotImageTemplates.ONLINE, Map.of());
            case "performance" -> templateImage(EasyBotImageTemplates.PERFORMANCE, Map.of());
            case "statistics" -> {
                String player = resolvePlayer(match.args(), identity);
                yield player.isBlank() ? Result.text("请发送「玩家统计 游戏ID」查询。\n" + unknownPlayer(identity))
                        : templateImage(EasyBotImageTemplates.STATISTICS, Map.of("player", player));
            }
            case CommandSettings.ACTION_PLAYER -> {
                String player = resolvePlayer(match.args(), identity);
                yield player.isBlank() ? Result.text(unknownPlayer(identity) + "\n也可以发送「" + match.label() + " 玩家ID」查询指定玩家。")
                    : templateImage("builtin-player-card", Map.of("player", player));
            }
            default -> Result.text(match.command().replyHint());
        };
    }

    private static boolean active(CommandSettings commands, String action, String scope) {
        var command = commands.command(action);
        return command.enabled() && command.supports(scope);
    }

    private Result templateImage(String id, Map<String,Object> variables) {
        if (templates == null) return Result.text("图片服务尚未就绪。");
        try {
            return Result.image(templates.render(id, variables).content(), "");
        } catch (RuntimeException error) {
            return Result.text("图片生成失败，请稍后重试。");
        }
    }

    private Result registration(PluginMessagingIdentity identity) {
        if (identity == null) {
            return registration("official", "", "");
        }
        if (registration == null) {
            return Result.text("注册审核联动尚未接入，请前往官网查看注册审核页面。");
        }
        RegistrationReviewIntegration.Status state = registration.status(identity);
        return registrationResult(state);
    }

    private Result addWebsiteProfile(String playerName, PluginMessagingIdentity identity, String scope, String groupId) {
        if ("group".equals(scope)) {
            var group = settings.group(groupId);
            if (!group.enabled() || !group.bindEnabled()) return Result.text("该群未开启账号绑定");
        }
        if (playerName.isBlank()) return Result.text("请发送「添加小号 游戏ID」。角色须已属于你验证过 QQ 的官网账号。");
        if (websiteBinding == null) return Result.text("官网角色绑定暂不可用，请稍后重试。");
        try {
            var outcome = websiteBinding.addProfile(identity, playerName);
            return Result.text("游戏角色「" + outcome.record().playerName() + "」已绑定。");
        } catch (QqRobotException exception) {
            return Result.text(exception.getMessage());
        }
    }

    private Result registration(String platform, String identity, String groupId) {
        if (registration == null) {
            return Result.text("注册审核联动尚未接入，请前往官网查看注册审核页面。");
        }
        RegistrationReviewIntegration.Status state = registration.status(platform, identity, groupId);
        return registrationResult(state);
    }

    private Result registrationResult(RegistrationReviewIntegration.Status state) {
        return Result.text(switch (state.state()) {
            case "disabled" -> "注册审核联动已关闭，请联系管理员。";
            case "unavailable" -> "注册审核插件当前不可用，请联系管理员。";
            case "unbound" -> BindingService.NOT_RECOGNIZED;
            case "not_started" -> "尚未发起注册审核，请打开：" + state.registrationUrl();
            case "passed" -> "问卷已通过，等待管理员确认。";
            case "approved" -> "注册审核已通过，可以继续使用群内功能。";
            default -> "当前注册审核状态：" + state.state() + "。审核入口：" + state.registrationUrl();
        });
    }

	private static String groupIdOf(PluginEvent event) {
		String scene = text(event.referrer().get("message_scene"), "");
		if (scene.isBlank() && event.nativeData() instanceof Map<?, ?> data) {
			scene = text(data.get("message_scene"), "");
		}
		String type = text(event.referrer().get("identityType"), "");
		if (List.of("c2c", "friend", "private").contains(scene.toLowerCase(java.util.Locale.ROOT))
				|| "user_openid".equalsIgnoreCase(type)
				|| C2C_MESSAGE_CREATE.equalsIgnoreCase(event.nativeType())) return "";
		return text(event.referrer().get("groupOpenid"), text(event.channelId(), ""));
	}

    private static PluginMessagingIdentity identityOf(PluginEvent event) {
        if (event == null || event.userId() == null || event.userId().isBlank()) {
            return null;
        }
        Map<String, Object> referrer = event.referrer();
        String protocol = text(referrer.get("protocol"), event.platform());
        if (protocol == null || protocol.isBlank()) {
            protocol = "official";
        }
		String groupId = groupIdOf(event);
        String type = text(referrer.get("identityType"), null);
        if (type == null || type.isBlank()) {
            type = "official".equalsIgnoreCase(protocol)
                    ? (groupId == null || groupId.isBlank() ? "user_openid" : "member_openid") : "qq";
        }
		return new PluginMessagingIdentity(protocol, type, event.userId(), text(referrer.get("appId"), null),
				groupId, event.connectionId());
    }

    /** 退群：立即失去进服资格并踢下线；停用登录 / 通知管理员仍等 10 分钟，由 {@link GroupLeaveService} 回调 {@link #settle}。 */
    private void handleMemberLeave(PluginEvent event) {
        var identity = groupIdentity(event);
        if (identity == null || leaves == null || operatorInsteadOfMember(event)) return;
        long at = timeOf(event);
        if (links != null) links.left(identity, at);
        kickLeaver(identity);
        if (BindSettings.LEAVE_OFF.equals(settings.bindSettings().groupLeaveMode())) return;
        leaves.begin(identity, "群 " + groupLabel(identity.groupOpenid()) + " 的成员 " + mask(event.userId()) + " 退群", at);
    }

    /** 开启「入群才能进服」时，把已不在任何已启用群内的官网账号名下全部在线角色踢下线。失败只记日志，等待期间会再试。 */
    private void kickLeaver(PluginMessagingIdentity identity) {
        if (kicker == null || links == null || websiteBinding == null || !settings.bindSettings().groupEntryRequired()) return;
        try {
            var owner = links.owner(identity);
            if (owner.isEmpty() || links.presence(owner.get()) != QqLinkService.Presence.OUT) return;
            kickRoles(owner.get(), LEFT_GROUP_KICK);
        } catch (RuntimeException | LinkageError error) {
            System.getLogger("qqrobot").log(System.Logger.Level.WARNING, "退群踢出未完成，稍后重试: " + error);
        }
    }

    private void kickRoles(Long owner, String reason) {
        for (String name : websiteBinding.activeRoles(owner)) {
            for (var dispatch : kicker.apply(name, reason)) {
                System.getLogger("qqrobot").log(System.Logger.Level.INFO, "退群踢出 " + dispatch.target()
                        + (dispatch.sent() ? " 已下发" : " 失败：" + dispatch.error()));
            }
        }
    }

    /** 老玩家在旧机器人那边解绑（退群）后踢下线；没开「入群才能进服」时只清掉标记。 */
    public void kickLegacyGone() {
        if (kicker == null || links == null || websiteBinding == null) return;
        links.drainLegacy(owner -> {
            if (settings.bindSettings().groupEntryRequired()) kickRoles(owner, GroupEntryGate.LEGACY_GONE);
        });
    }

    public GroupLeaveService groupLeaves(online.yudream.base.plugin.spi.system.storage.PluginDocumentStore documents, java.time.Clock clock) {
        return new GroupLeaveService(documents, settings, new GroupLeaveService.Settler() {
            @Override
            public GroupLeaveService.Outcome settle(PluginMessagingIdentity identity, String who, String mode) {
                return QqBotService.this.settle(identity, who, mode);
            }

            @Override
            public void stillWaiting(PluginMessagingIdentity identity) {
                kickLeaver(identity);
            }

            @Override
            public void gaveUp(String who) {
                leaveNotHandled(who);
            }
        }, clock);
    }

    /** 重新入群或在群里发言：取消等待中的退群处理。 */
    private void seenInGroup(PluginMessagingIdentity identity, PluginEvent event, String reason) {
        if (identity == null) return;
        long at = timeOf(event);
        if (links != null) links.back(identity, at);
        if (leaves != null) leaves.returned(identity, at, reason);
    }

    /** 已配置且启用的群里的成员身份（不含机器人自己）；其余事件返回 null。 */
    private PluginMessagingIdentity groupIdentity(PluginEvent event) {
        if (event.userId() == null || event.userId().isBlank() || event.userId().equals(event.selfId())) return null;
        if (settings.configuredGroup(groupIdOf(event)).filter(group -> group.enabled()).isEmpty()) return null;
        var identity = identityOf(event);
        return WebsiteGameBinding.usable(identity) ? identity : null;
    }

    /** 宿主遇到还没认出账号的群友 @ 机器人时先通知这里；认出后宿主再按原消息继续处理。消息里带数字的可能是验证码，留给验证码流程。 */
    public void onUnrecognized(PluginEvent event) {
        if (event == null || links == null || !settings.botSettings().enabled()) return;
        var member = groupIdentity(event);
        if (member == null || !QqLinkService.candidates(event.content()).isEmpty()) return;
        long at = timeOf(event);
        String how = "union";
        boolean linked = links.recognize(member, nicknameOf(event), UnionProbeService.unionOf(event), at);
        if (!linked && witness != null) {
            var qq = witness.await(numberOf(event), member.identity(), event.content(), BotMention.mentioned(event), at);
            how = qq.isPresent() ? "witness" : "none";
            linked = qq.isPresent() && links.recognizeQq(member, nicknameOf(event), qq.get(), at);
        }
        System.getLogger("qqrobot").log(System.Logger.Level.INFO, "群成员自动认人: {0} {1}", how, linked ? "已认出" : "未认出");
    }

    public void attachWitness(QqWitness witness) {
        this.witness = witness;
        shareTriggers();
    }

    /** 验证码关联后，旁证也证明是登记的那个 QQ 时马上可用；证明不了的说清楚要等多久。 */
    private void replyLinked(PluginEvent event, PluginMessagingIdentity member, String text) {
        if (!links.waiting(member)) {
            send(event, new PluginMessageContent(PluginMessageContent.Type.TEXT, text, null, referrer(event)));
            return;
        }
        Runnable reply = () -> {
            boolean proven = false;
            try {
                long at = timeOf(event);
                proven = links.recognize(member, nicknameOf(event), UnionProbeService.unionOf(event), at)
                        || witness != null && witness.await(numberOf(event), member.identity(), event.content(), BotMention.mentioned(event), at)
                        .filter(qq -> links.recognizeQq(member, nicknameOf(event), qq, at)).isPresent();
            } catch (RuntimeException error) {
                unrecognizedFailed(error);
            }
            send(event, new PluginMessageContent(PluginMessageContent.Type.TEXT,
                    text + (proven ? "\n群里的指令现在就能用。" : "\n背包、查询现在就能用；为防冒用，其他指令 24 小时后可用。"), null, referrer(event)));
        };
        if (witness == null) reply.run();
        else Thread.startVirtualThread(reply);
    }

    private String numberOf(PluginEvent event) {
        return settings.configuredGroup(groupIdOf(event)).map(group -> group.shownNumber()).orElse("");
    }

    private String unknownPlayer(PluginMessagingIdentity identity) {
        return identity != null && links != null && links.owner(identity).isPresent()
                ? "你的官网账号下还没有可用的游戏角色，请到官网个人中心查看。" : BindingService.NOT_RECOGNIZED;
    }

    /** 官方事件没有给出 member_openid 时，宿主会拿操作者（踢人的管理员）顶替；不能把他当成退群的人。 */
    private static boolean operatorInsteadOfMember(PluginEvent event) {
        return event.nativeData() instanceof Map<?, ?> data && data.get("native") instanceof Map<?, ?> raw
                && text(raw.get("member_openid"), "").isBlank() && !text(raw.get("op_member_openid"), "").isBlank();
    }

    private String groupLabel(String groupId) {
        String name = settings.group(groupId).displayName();
        return name.isBlank() ? mask(groupId) : name;
    }

    /** 事件自带的发生时间（秒）；没有时用当前时间。 */
    private static long timeOf(PluginEvent event) {
        long seconds = QqLinkService.number(event.sequence());
        return seconds >= 1_000_000_000L && seconds < 100_000_000_000L ? seconds * 1000 : System.currentTimeMillis();
    }

    private static String nicknameOf(PluginEvent event) {
        if (event.nativeData() instanceof Map<?, ?> data) {
            for (String key : List.of("sender_card", "sender_nickname")) {
                String value = text(data.get(key), "");
                if (!value.isBlank()) return value;
            }
        }
        return currentCard(event);
    }

    /** 等待到期后的处理。账号或角色查不到时抛异常，由等待服务稍后重试，期间不停用任何人。 */
    GroupLeaveService.Outcome settle(PluginMessagingIdentity identity, String who, String mode) {
        boolean lock = BindSettings.LEAVE_LOCK.equals(mode);
        if (websiteBinding == null) {
            if (!lock) return new GroupLeaveService.Outcome("notified", List.of());
            var removed = bindings.unbindIdentity(identity.identity(), identity.protocol(), identity.connectionId(),
                    identity.groupOpenid());
            noticeUnbound(who, removed.size());
            noticeKept(who, bindings.lastRevokeFailures());
            return new GroupLeaveService.Outcome("locked", List.of());
        }
        var owner = links == null ? bindings.siteOwner(identity) : links.owner(identity);
        if (owner.isEmpty()) {
            if (lock) unbindWithoutSiteAccount(who, identity);
            else notices.publish("warning", "QQ 退群未对应官网账号", who + "，没有找到对应的官网账号，未停用任何游戏登录。");
            return new GroupLeaveService.Outcome("unlinked", List.of());
        }
        if ((links != null && links.presentElsewhere(owner.get(), identity))
                || (membership != null && !"official".equals(identity.protocol())
                && membership.roster(owner.get().toString()) == online.yudream.base.plugin.registrationprovision.api.QqGroupMembership.Status.IN_GROUP)) {
            return new GroupLeaveService.Outcome("other-group", List.of());
        }
        if (lock) return lockSiteAccount(who, owner.get(), identity);
        var players = websiteBinding.activeRoles(owner.get());
        if (!players.isEmpty()) {
            boolean gated = links != null && settings.bindSettings().groupEntryRequired() && links.presence(owner.get()) == QqLinkService.Presence.OUT;
            notices.publish("info", "QQ 退群（只通知）", who + "，其官网账号下 " + players.size() + " 个角色"
                    + (gated ? "不在群内期间不能进服" : "仍可登录") + "（" + String.join("、", players) + "）。当前为只通知模式，没有停用"
                    + (gated ? "，重新入群后自动恢复。" : "。"));
        }
        return new GroupLeaveService.Outcome("notified", players);
    }

    void leaveNotHandled(String who) {
        notices.publish("warning", "QQ 退群解绑未完成",
                who + "，官网账号或角色暂时无法查询，没有停用游戏登录，绑定已保留，请管理员核对后手动处理。");
    }

    /** 以官网账号为准：停用其主号与全部小号，再清理这个消息身份的绑定记录（补充，重复停用无副作用）。 */
    private GroupLeaveService.Outcome lockSiteAccount(String who, Long owner, PluginMessagingIdentity identity) {
        var result = websiteBinding.lockAllRoles(owner);
        var removed = bindings.unbindIdentity(identity.identity(), identity.protocol(), identity.connectionId(),
                identity.groupOpenid(), uuid -> {
                    if (result.failedUuids().contains(BindingService.canonicalUuid(uuid))) {
                        throw QqRobotException.conflict("游戏登录停用失败，保留绑定");
                    }
                    websiteBinding.revokeGameLogin(owner, uuid);
                });
        if (!result.locked().isEmpty()) {
            notices.publish("info", "QQ 退群停用",
                    who + "，已停用其官网账号下 " + result.locked().size() + " 个角色的游戏登录（"
                            + String.join("、", result.locked()) + "），解除 " + removed.size()
                            + " 条绑定。角色名保留，重新入群后可在官网重新开通。");
        } else {
            noticeUnbound(who, removed.size());
        }
        if (!result.failed().isEmpty()) {
            notices.publish("warning", "QQ 退群停用未完成",
                    who + "，" + result.failed().size() + " 个角色的游戏登录停用失败，仍可登录，绑定已保留，请管理员处理："
                            + String.join("、", result.failed()));
        }
        noticeKept(who, bindings.lastRevokeFailures().stream()
                .filter(record -> !result.failedUuids().contains(BindingService.canonicalUuid(record.playerUuid()))).toList());
        return new GroupLeaveService.Outcome(result.failed().isEmpty() ? "locked" : "partial", result.locked());
    }

    /** 没有对应的官网账号：不停用任何人。只解除不属于官网角色的旧绑定；属于官网角色的绑定保留，交给管理员。 */
    private void unbindWithoutSiteAccount(String who, PluginMessagingIdentity identity) {
        var removed = bindings.unbindIdentity(identity.identity(), identity.protocol(), identity.connectionId(),
                identity.groupOpenid(), uuid -> {
                    if (websiteBinding.websiteRole(uuid)) {
                        throw QqRobotException.conflict("角色属于官网账号，但退群身份没有对应的官网账号");
                    }
                });
        var kept = bindings.lastRevokeFailures();
        notices.publish("warning", "QQ 退群未对应官网账号",
                who + "，没有找到对应的官网账号，未停用任何游戏登录。"
                        + (removed.isEmpty() ? "" : "已解除 " + removed.size() + " 条旧绑定。")
                        + (kept.isEmpty() ? "" : "以下角色的绑定已保留，请管理员核对：" + playerNames(kept)));
    }

    private void noticeUnbound(String who, int count) {
        if (count > 0) notices.publish("info", "QQ 退群解绑",
                who + "，已自动解绑 " + count + " 个游戏账号（主号与小号的游戏登录已停用，保留角色名，回群后可在官网重新开通）。");
    }

    private void noticeKept(String who, List<online.yudream.plugin.qqrobot.domain.BindingRecord> kept) {
        if (!kept.isEmpty()) notices.publish("warning", "QQ 退群解绑未完成",
                who + "，" + kept.size() + " 个游戏账号的游戏登录停用失败，绑定已保留，请稍后在绑定管理中删除：" + playerNames(kept));
    }

    private static String playerNames(List<online.yudream.plugin.qqrobot.domain.BindingRecord> records) {
        return records.stream().map(record -> record.playerName()).collect(java.util.stream.Collectors.joining("、"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> memberData(PluginEvent event) {
        if (event == null || !(event.nativeData() instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, value) -> result.put(String.valueOf(key), value));
        Object nested = result.get("native");
        if (nested instanceof Map<?, ?> values) {
            values.forEach((key, value) -> result.putIfAbsent(String.valueOf(key), value));
        }
        Object sender = result.get("sender");
        if (sender instanceof Map<?, ?> values) {
            values.forEach((key, value) -> result.putIfAbsent(String.valueOf(key), value));
        }
        Object member = result.get("member");
        if (member instanceof Map<?, ?> values) {
            values.forEach((key, value) -> result.putIfAbsent(String.valueOf(key), value));
        }
        return result;
    }

    private static String currentCard(PluginEvent event) {
        Map<String, Object> data = memberData(event);
        for (String key : List.of("card", "member_card", "nickname", "member_nickname", "display_name")) {
            Object value = data.get(key);
            if (value != null && !String.valueOf(value).isBlank()) return String.valueOf(value);
        }
        return "";
    }

    private static String text(Object value, String fallback) {
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }

    /**
     * 群内兑换「进服拦截」签发的验证码。
     *
     * <p>进服流程是：玩家登录 → 服务端拦住并发一串验证码 → 玩家把码发到群里 →
     * 这里完成绑定 → 服务端立即收到 {@code bind.released} 并放行。
     * 因此这一步必须先于普通指令匹配：玩家往往只发一串数字，不会带关键词。</p>
     *
     * <p>只有确实存在待兑换的码时才返回结果；否则返回 {@code null}，
     * 让调用方继续按普通指令处理（例如 qq-binding 的系统账号绑定码）。</p>
     */
    private Result redeemBindCode(String content, String openid, String scope,
                                  String groupId, PluginMessagingIdentity identity) {
		if (content == null || content.isBlank()) return null;
		String code = content.trim();
		// 群里的官网码由 QqLinkService 处理；这里只保留私聊的后台绑定码。
		if (code.matches("\\d{6}") && !"group".equals(scope)) {
			if (users == null || siteCodes == null || identity == null || openid == null || openid.isBlank()) {
				return Result.text("站点身份绑定服务暂不可用，请稍后重试。");
			}
			try {
				Long owner = siteCodes.consume(code);
				users.bindMessagingIdentityOnce(owner, identity);
				return Result.text("消息身份绑定成功，官网可查询此身份名下的游戏账号。");
			} catch (RuntimeException exception) {
				return Result.text(exception.getMessage() == null ? "身份绑定失败，请在官网重新获取绑定码。" : exception.getMessage());
			}
		}
		if (bridge == null) return null;
        // 纯码或「绑定 码」两种写法都会被上面归一到这里，多一带了空格的情况一并清掉。
        if (code.contains(" ")) {
            return null;
        }
        if (code.length() > 16) {
            return null;
        }
        if (bridge.pendingCode(code).isEmpty()) {
            return null;
        }
        if ("group".equals(scope) && groupId != null && !groupId.isBlank()) {
            var group = settings.group(groupId);
            if (!group.enabled() || !group.bindEnabled()) {
                return Result.text("该群不提供账号绑定服务，请到账号服务群发送验证码。");
            }
            if (registration != null && identity != null) {
                Optional<String> gate = registration.groupGate(identity);
                if (gate.isPresent()) return Result.text(gate.get());
            }
        }
		var result = bridge.redeem(code, openid, socialNameOf(identity), groupId,
				identity == null ? "" : identity.connectionId(), identity == null ? "" : identity.protocol());
        return result.map(value -> Result.text(value.message())).orElse(null);
    }

    /** 群名片变动频繁，昵称只用于展示；取不到就留空，不影响绑定本身。 */
    private static String socialNameOf(PluginMessagingIdentity identity) {
        return identity == null || identity.identity() == null ? "" : identity.identity();
    }

	private Result bind(String openid, String groupId, String connectionId, String args,
			CommandSettings commands, String protocol) {
		String keyword = commands.command(CommandSettings.ACTION_BIND).label();
		BindSettings bind = settings.bindSettings();
		if (!BindSettings.MODE_TRUST.equals(bind.bindMode())) {
			return Result.text("请先进入游戏获取验证码，再发送「" + keyword + " 验证码」完成绑定。"
					+ (bind.noKeywordMode() ? "也可以直接发送验证码。" : ""));
		}
		boolean explicitPlayer = args.startsWith("玩家 ");
		String player = explicitPlayer ? args.substring(3).trim() : args.trim();
		if (!explicitPlayer && (player.matches("\\d{4,12}") || player.matches("(?i)G\\d{6}"))) {
			return Result.text("游戏验证码无效或已过期，请重新进服获取；群内取得的码须由对应玩家在游戏执行 /qqbind 验证码。纯数字游戏 ID 请发送「"
					+ keyword + " 玩家 游戏ID」。");
		}
		if (player.isBlank()) {
			return Result.text("当前为社交平台信任模式，请发送「" + keyword + " 游戏ID」。");
		}
		try {
			player = BindingService.normalizePlayer(player, bind.forbidChinese());
			if (bridge == null) return Result.text("绑定服务暂不可用，请稍后重试。");
			return Result.text(bridge.bindTrusted(player, openid, groupId, connectionId, protocol).message());
		} catch (QqRobotException exception) {
			return Result.text(exception.getMessage());
		}
	}

	private Result unbind(PluginMessagingIdentity identity, String args, CommandSettings commands) {
		if (!settings.bindSettings().allowUnbind()) return Result.text("管理员已关闭解绑功能。");
		if (bindings == null || bridge == null) return Result.text("绑定服务暂不可用，请稍后重试。");
		// 玩家还能在官网否认这条关联，期间不能用它解绑游戏账号
		if (links != null && links.pendingOwner(identity).isPresent()) return Result.text("这个 QQ 关联官网账号还不到 24 小时，暂不能在群里解绑，请到官网操作。");
		var records = bindings.owned(identity.identity(), identity.protocol(), identity.connectionId(), identity.groupOpenid());
		String player = args.trim();
		if (player.isBlank()) {
			if (records.isEmpty()) return Result.text("群里没有单独绑定过游戏账号。要解绑小号，请到官网个人中心操作。");
			if (records.size() > 1) return Result.text("你绑定了多个游戏账号："
					+ records.stream().map(record -> record.playerName()).collect(java.util.stream.Collectors.joining("、"))
					+ "。请发送「" + commands.command(CommandSettings.ACTION_UNBIND).label() + " 游戏ID」指定要解绑的账号。");
			player = records.getFirst().playerName();
		}
		try {
			var removed = bridge.unbindOwned(identity.identity(), identity.protocol(), identity.connectionId(), identity.groupOpenid(), player);
			return Result.text(removed.isPresent() ? "已解除游戏账号「" + removed.get().playerName() + "」的绑定。"
					: "未找到当前消息身份拥有的该游戏绑定。");
		} catch (QqRobotException exception) {
			return Result.text(exception.getMessage());
		}
	}

    /**
     * 容器类指令：把玩家名（指令参数）翻译成在线玩家，向服务端要图。
     *
     * <p>QQ 官方接口不能主动拉取用户资料，所以这里要求带上游戏 ID；管理员
     * 代查也可以用同样的写法。服务端返回 Base64 PNG，直接走富媒体接口发图。</p>
     */
    private Result container(CommandMatcher.Match match, String openid, PluginMessagingIdentity identity, String choiceKey) {
        String[] args = match.args().isBlank() ? new String[0] : match.args().trim().split("\\s+");
        boolean shulker = CommandSettings.ACTION_SHULKER.equals(match.action());
        int index = 0;
        String explicit = args.length == 0 ? "" : args[0];
        if (shulker && args.length > 0) {
            String number = args[args.length - 1];
            if (number.matches("[0-9]{1,3}")) {
                index = Integer.parseInt(number);
                if (args.length == 1) explicit = "";
            }
        }
        List<BindingService.OwnRole> owned;
        try {
            owned = ownRoles(identity);
        } catch (QqRobotException exception) {
            return Result.text(exception.getMessage());
        }
        List<String> players = owned.stream().map(BindingService.OwnRole::name).toList();
        if (explicit.isBlank() && players.size() > 1) {
            Choice choice = new Choice(match.action(), players, "", index, System.currentTimeMillis() + 120_000);
            choices.put(choiceKey, choice);
            return Result.text(choicePrompt(choice));
        }
        String player = explicit.isBlank() ? (players.isEmpty() ? "" : players.getFirst()) : explicit;
        if (player.isBlank()) {
            return Result.text(unknownPlayer(identity) + "\n有多个角色时，可以在指令末尾写上自己的游戏 ID。");
        }
        var ownedPlayer = owned.stream().filter(role -> role.name().equalsIgnoreCase(player)).findFirst();
        var inventoryPolicy = settings.configuredGroup(identity == null ? null : identity.groupOpenid());
        boolean queryOthers = inventoryPolicy
                .filter(group -> group.enabled() && group.queryEnabled() && group.queryOtherInventories()).isPresent();
        if (ownedPlayer.isEmpty() && !queryOthers) return Result.text("当前只允许查询本人绑定角色的物品。");
        String uuid = ownedPlayer.map(BindingService.OwnRole::uuid).orElse("");
        if (ownedPlayer.isPresent() && uuid.isBlank()) return Result.text("该角色是旧绑定，请先验证游戏身份后查询。");
        if (bridge == null) {
            return Result.text("服务端桥接未就绪，暂时无法获取背包数据。");
        }
        String serverId = inventoryPolicy.map(group -> group.inventoryServerId()).orElse("");
        Optional<BridgeHub.PendingRender> pending = serverId.isBlank()
                ? bridge.requestContainer(player, uuid, match.action(), index)
                : bridge.requestContainer(player, uuid, match.action(), index, serverId);
        if (pending.isEmpty()) {
            return Result.text("当前没有已连接的服务端，无法获取 " + player + " 的背包。");
        }
        BridgeHub.PendingRender render = pending.get();
        try {
            JsonNode result = render.future().get(RENDER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!result.path("ok").asBoolean(false)) {
                return Result.text(result.path("message").asText("渲染失败，请稍后再试。"));
            }
            JsonNode options = result.path("choices");
            if (options.isArray() && !options.isEmpty()) {
                List<String> labels = new java.util.ArrayList<>();
                options.forEach(option -> labels.add(option.asText()));
                Choice choice = new Choice(CommandSettings.ACTION_SHULKER, List.copyOf(labels), player, 0, System.currentTimeMillis() + 120_000);
                choices.put(choiceKey, choice);
                String preview = result.path("image").asText("");
                if (preview.startsWith("base64://")) return Result.image(Base64.getDecoder().decode(preview.substring(9)), choicePrompt(choice));
                return Result.text(choicePrompt(choice));
            }
            String image = result.path("image").asText("");
            if (image.startsWith("base64://")) {
                return Result.image(Base64.getDecoder().decode(image.substring(9)),
                        result.path("title").asText(""));
            }
            return Result.text("渲染完成，但图片数据为空。");
        } catch (java.util.concurrent.TimeoutException exception) {
            return Result.text(player + " 的背包渲染超时（服务端可能繁忙），请稍后再试。");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Result.text("渲染被中断。");
        } catch (Exception exception) {
            return Result.text("渲染失败：" + exception.getMessage());
        }
    }

    /**
     * 指令参数优先；不写玩家名时按 QQ openid 反查已绑定的游戏账号。
     *
     * <p>没有绑定服务（单测）或未绑定时返回空串，由调用方提示先绑定。
     * 容器查询会通过会话选择处理多个账号，显式参数可指定玩家。</p>
     */
	private String resolvePlayer(String args, PluginMessagingIdentity identity) {
		String explicit = args == null || args.isBlank() ? "" : args.trim().split("\\s+")[0];
		if (!explicit.isBlank()) return explicit;
		if (bindings == null || identity == null) return "";
		try {
			return ownRoles(identity).stream().map(BindingService.OwnRole::name).findFirst().orElse("");
		} catch (QqRobotException unavailable) {
			return "";
		}
	}

	/** 发言人自己的游戏角色。认出官网账号后直接用账号名下的角色，不要求再单独绑定。 */
	private List<BindingService.OwnRole> ownRoles(PluginMessagingIdentity identity) {
		if (bindings == null || identity == null) return List.of();
		Long owner = (links != null ? links.owner(identity) : bindings.siteOwner(identity)).orElse(null);
		return bindings.ownRoles(owner, bindings.owned(identity.identity(), identity.protocol(), identity.connectionId(), identity.groupOpenid()));
	}

    private static String openid(JsonNode event) {
        JsonNode data = event.path("d").isObject() ? event.path("d") : event;
        String type = event.path("t").asText(event.path("event").asText(""));
        if (GROUP_AT_MESSAGE_CREATE.equals(type) || C2C_MESSAGE_CREATE.equals(type)) {
            String scoped = data.path("author").path(GROUP_AT_MESSAGE_CREATE.equals(type)
                    ? "member_openid" : "user_openid").asText("");
            if (!scoped.isBlank()) return scoped;
            return data.path("openid").asText("");
        }
        String direct = event.path("openid").asText("");
        if (!direct.isBlank()) {
            return direct;
        }
        String nested = data.path("openid").asText("");
        if (!nested.isBlank()) {
            return nested;
        }
        String author = data.path("author").path("union_openid").asText("");
        if (!author.isBlank()) {
            return author;
        }
        String member = data.path("author").path("member_openid").asText("");
        if (!member.isBlank()) {
            return member;
        }
        return data.path("author").path("user_openid").asText("");
    }

    /** openid 与 QQ 号是用户隐私标识（通知接口公开只读）：长标识留前后各 4 位，QQ 号等短标识只留前后各 2 位。 */
    static String mask(String value) {
        if (value == null || value.length() <= 4) return value == null ? "" : value;
        if (value.length() < 16) return value.substring(0, 2) + "…" + value.substring(value.length() - 2);
        return value.substring(0, 4) + "…" + value.substring(value.length() - 4);
    }

    /** 供上层读取机器人密钥（AppSecret）；缺省实现返回空，便于单测。 */
    @FunctionalInterface
    public interface SecretReader {
        Optional<String> read(String name);
    }

    /**
     * 一次回复：要么是文本，要么是图片。图片优先，文本作为图片消息的说明
     * （官方图片消息没有 caption 时留空）。
     */
    public record Result(String text, byte[] image) {
        public static Result empty() {
            return new Result("", null);
        }

        public static Result text(String value) {
            return new Result(value == null ? "" : value, null);
        }

        public static Result image(byte[] content, String caption) {
            return new Result(caption == null ? "" : caption, content);
        }

        public boolean hasImage() {
            return image != null && image.length > 0;
        }
    }
}
