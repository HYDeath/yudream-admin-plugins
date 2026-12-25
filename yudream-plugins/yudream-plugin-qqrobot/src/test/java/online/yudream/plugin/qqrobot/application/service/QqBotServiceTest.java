package online.yudream.plugin.qqrobot.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.qqrobot.domain.BindSettings;
import online.yudream.plugin.qqrobot.domain.CommandSettings;
import online.yudream.plugin.qqrobot.domain.QqBotSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QqBotServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final MemoryStore store = new MemoryStore();
    private final SettingsService settings = new SettingsService(store);
    private final BindCodeService codes = new BindCodeService();
    private final NoticeService notices = new NoticeService(store);
    private final QqBotService bot = new QqBotService(settings, codes, notices, null);

    @BeforeEach
    void enableBot() {
        QqBotSettings defaults = QqBotSettings.defaults();
        settings.saveBotSettings(new QqBotSettings(true, "102000000", defaults.appSecretRef(),
                defaults.webhookPath(), defaults.apiBase(), true, true, true,
                defaults.friendAddMessage(), defaults.groupAddMessage(), true));
    }

    @Test
    void siteCodesRespectKeywordAndIndependentAction() throws Exception {
        settings.saveBindSettings(BindSettings.fromDocument(Map.of("noKeywordMode", false)));
        assertEquals("", privateReply("123456"));
        assertTrue(privateReply("站点绑定 123456").contains("站点身份绑定服务"));
        assertTrue(privateReply("绑定 123456").contains("站点身份绑定服务"));
        settings.saveCommandSettings(new CommandSettings(false, List.of(), true, List.of(
                new CommandSettings.CommandBinding(CommandSettings.ACTION_SITE_BIND, "站点绑定",
                        List.of("站点绑定"), false, List.of("private", "group"), ""))));
        settings.saveBindSettings(BindSettings.defaults());
        assertEquals("", privateReply("123456"));
        assertTrue(privateReply("绑定 123456").contains("未开启站点身份绑定"));
        assertTrue(privateReply("绑定 Steve").contains("验证码"));
    }

    private String privateReply(String content) throws Exception {
        return String.valueOf(bot.handle(mapper.valueToTree(Map.of("t", "C2C_MESSAGE_CREATE",
                "openid", "TEST-IDENTITY", "content", content))).get("reply"));
    }

    @Test
    void disabledBotIgnoresEvents() throws Exception {
        QqBotSettings current = settings.botSettings();
        settings.saveBotSettings(new QqBotSettings(false, current.appId(), current.appSecretRef(),
                current.webhookPath(), current.apiBase(), true, true, true,
                current.friendAddMessage(), current.groupAddMessage(), true));

        Map<String, Object> result = bot.handle(mapper.readTree("""
                {"t":"FRIEND_ADD","openid":"A1B2C3D4E5F6A1B2"}
                """));

        assertEquals("", result.get("reply"));
        assertEquals("机器人未启用", result.get("ignored"));
    }

    @Test
    void friendAddReturnsBindingGuide() throws Exception {
        Map<String, Object> result = bot.handle(mapper.readTree("""
                {"t":"FRIEND_ADD","openid":"A1B2C3D4E5F6A1B2","timestamp":1784570523,
                 "scene":2003,"scene_param":"callback_abc",
                 "author":{"union_openid":"DB85A74E07BA08B5"}}
                """));

        assertEquals("FRIEND_ADD", result.get("event"));
        assertEquals("A1B2C3D4E5F6A1B2", result.get("openid"));
        assertTrue(String.valueOf(result.get("reply")).contains("绑定"));
        assertEquals(1, notices.active().size());
        assertTrue(String.valueOf(notices.active().getFirst().get("message")).contains("A1B2…A1B2"));
    }

    @Test
    void friendAddFallsBackToUnionOpenid() throws Exception {
        Map<String, Object> result = bot.handle(mapper.readTree("""
                {"t":"FRIEND_ADD","author":{"union_openid":"DB85A74E07BA08B5"}}
                """));
        assertEquals("DB85A74E07BA08B5", result.get("openid"));
    }

    @Test
    void privateMessageDirectsPlayerToGameWithoutIssuingCode() throws Exception {
        settings.saveBindSettings(new BindSettings("dual", List.of(), 2, 5, 4, false,
                true, true, "", "numeric", "绑定", "解绑", "", "", "", "", "", List.of()));
        Map<String, Object> result = bot.handle(mapper.readTree("""
                {"t":"C2C_MESSAGE_CREATE","openid":"OPENID-1","content":"绑定 Steve"}
                """));
        String reply = String.valueOf(result.get("reply"));
        assertTrue(reply.contains("验证码"));
        assertTrue(reply.contains("进入游戏"));
        assertEquals(0, codes.pendingCount());
    }

    /** 官方回调把事件体包在 d 里；这里必须和真实 payload 一样能命中指令。 */
    @Test
    void officialEnvelopeReadsContentFromDataNode() throws Exception {
        settings.saveBindSettings(new BindSettings("dual", List.of(), 2, 5, 4, false,
                true, true, "", "numeric", "绑定", "解绑", "", "", "", "", "", List.of()));
        Map<String, Object> result = bot.handle(mapper.readTree("""
                {"t":"C2C_MESSAGE_CREATE","id":"event-1","d":{
                  "id":"msg-1","content":"绑定 Steve","timestamp":"2026-11-10T00:40:10+08:00",
                  "author":{"user_openid":"OPENID-NESTED"}}}
                """));
        assertEquals("OPENID-NESTED", result.get("openid"));
        assertTrue(String.valueOf(result.get("reply")).contains("验证码"));
    }

    @Test
    void officialEnvelopeReadsGroupMemberOpenid() throws Exception {
        Map<String, Object> result = bot.handle(mapper.readTree("""
                {"t":"GROUP_AT_MESSAGE_CREATE","d":{
                  "id":"msg-2","content":" 在线","group_openid":"GROUP-1",
                  "author":{"union_openid":"UNION-OTHER","member_openid":"MEMBER-1"}}}
                """));
        assertEquals("MEMBER-1", result.get("openid"));
        assertFalse(String.valueOf(result.get("reply")).isBlank());
    }

    @Test
    void chinesePlayerNameIsRejected() throws Exception {
        configureBinding(Map.of("bindMode", "trust"));
        Map<String, Object> result = bot.handle(mapper.readTree("""
                {"t":"C2C_MESSAGE_CREATE","openid":"OPENID-1","content":"绑定 史蒂夫"}
                """));
        assertTrue(String.valueOf(result.get("reply")).contains("中文"));
    }

    @Test
    void openidMaskKeepsBothEnds() {
        assertEquals("", QqBotService.mask(""));
        assertEquals("ABC", QqBotService.mask("ABC"));
        assertEquals("12…45", QqBotService.mask("12345"));
        assertEquals("12…90", QqBotService.mask("1234567890"));
        assertEquals("C3D4…E5F6", QqBotService.mask("C3D4E5F6A1B2C3D4E5F6A1B2C3D4E5F6"));
    }

    @Test
    void myInventoryUsesBoundPlayerWithoutName() throws Exception {
        BindingService bindings = new BindingService(store, settings);
		bindings.bindWithResult("OPENID-BOUND", "小明", "Steve", "survival-a", "", "", "official",
                "cdb99330-7572-451f-92af-551feed60119");
        QqBotService bound = new QqBotService(settings, codes, notices, null, bindings,
                name -> Optional.empty(), new QqApiClient());

        Map<String, Object> result = bound.handle(mapper.readTree("""
                {"t":"C2C_MESSAGE_CREATE","openid":"OPENID-BOUND","content":"我的背包"}
                """));

        String reply = String.valueOf(result.get("reply"));
        // 没有桥接时回桥接未就绪；关键是它没有要求再带玩家名。
        assertTrue(reply.contains("桥接") || reply.contains("Steve"), reply);
        assertFalse(reply.contains("请发送「背包 玩家ID"), reply);
    }

    /** 正式服上没有任何单独绑定的记录：认出官网账号后就该直接用账号名下的角色。 */
    @Test
    void myInventoryUsesWebsiteRolesOfRecognizedMember() throws Exception {
        var user = new online.yudream.base.plugin.spi.system.user.PluginUserProfile[1];
        var identity = new online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity("official", "member_openid", "member", "app", "group-a", "bot-a");
        var users = (online.yudream.base.plugin.spi.system.user.PluginUserService) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{online.yudream.base.plugin.spi.system.user.PluginUserService.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "findByMessagingIdentity" -> Optional.ofNullable(user[0]);
                    case "listMessagingIdentities" -> List.of(identity);
                    default -> null;
                });
        user[0] = profile(7L);
        enableAutoUnbind();
        BindingService bindings = new BindingService(store, settings, users, java.time.Clock.systemUTC());
        var roles = new LinkedHashMap<String, String>();
        roles.put("cdb99330-7572-451f-92af-551feed60119", "Main_One");
        bindings.playableRoles(owner -> owner == 7L ? roles : Map.of());
        QqBotService service = bindingBot(bindings);
        java.util.List<String> sent = new java.util.ArrayList<>(), requested = new java.util.ArrayList<>();
        service.attachMessaging((online.yudream.base.plugin.spi.system.messaging.PluginMessagingService) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{online.yudream.base.plugin.spi.system.messaging.PluginMessagingService.class}, (proxy, method, args) -> {
                    var content = ((online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest) args[0]).content();
                    sent.add(content.type() + ":" + content.content());
                    return java.util.concurrent.CompletableFuture.completedFuture(null);
                }));
        service.attachBridge(new online.yudream.plugin.qqrobot.bridge.BridgeHub(settings, codes, bindings, null, null, null, null) {
            @Override public Optional<PendingRender> requestContainer(String player, String uuid, String action, int index) {
                requested.add(player + ":" + uuid + ":" + action);
                return Optional.of(new PendingRender("request", "survival", java.util.concurrent.CompletableFuture.completedFuture(
                        mapper.createObjectNode().put("ok", true).put("image", "base64://AQID"))));
            }
        });
        service.onEvent(queryEvent("group-a", "我的背包"));
        assertEquals(List.of("Main_One:cdb99330-7572-451f-92af-551feed60119:inventory"), requested, () -> sent.toString());
        assertTrue(sent.getLast().startsWith("IMAGE"), () -> sent.toString());

        roles.put("cdb99330-7572-451f-92af-551feed60120", "Alt_Two");
        service.onEvent(queryEvent("group-a", "我的背包"));
        assertTrue(sent.getLast().contains("1. Main_One") && sent.getLast().contains("2. Alt_Two"), () -> sent.toString());
        service.onEvent(queryEvent("group-a", "2"));
        assertEquals("Alt_Two:cdb99330-7572-451f-92af-551feed60120:inventory", requested.getLast());
        service.onEvent(queryEvent("group-a", "我的背包 Stranger"));
        assertEquals(2, requested.size(), "不能查别人的背包");

        bindings.playableRoles(owner -> { throw QqRobotException.unavailable("暂时查不到你的游戏角色，请稍后再试"); });
        service.onEvent(queryEvent("group-a", "我的背包"));
        assertTrue(sent.getLast().contains("请稍后再试"), () -> sent.toString());
        user[0] = null;
        service.onEvent(queryEvent("group-a", "我的背包"));
        assertEquals(2, requested.size());
    }

    private static online.yudream.base.plugin.spi.system.user.PluginUserProfile profile(long id) throws Exception {
        var type = online.yudream.base.plugin.spi.system.user.PluginUserProfile.class.getRecordComponents();
        Object[] values = new Object[type.length];
        for (int index = 0; index < type.length; index++) if (type[index].getName().equals("id")) values[index] = id;
        return (online.yudream.base.plugin.spi.system.user.PluginUserProfile) online.yudream.base.plugin.spi.system.user.PluginUserProfile.class
                .getDeclaredConstructors()[0].newInstance(values);
    }

    @Test
    void myInventoryWithoutBindingAsksToBind() throws Exception {
        BindingService bindings = new BindingService(store, settings);
        QqBotService bound = new QqBotService(settings, codes, notices, null, bindings,
                name -> Optional.empty(), new QqApiClient());

        Map<String, Object> result = bound.handle(mapper.readTree("""
                {"t":"C2C_MESSAGE_CREATE","openid":"OPENID-NONE","content":"我的背包"}
                """));

        assertTrue(String.valueOf(result.get("reply")).contains("还没认出你的官网账号"));
    }

    @Test
    void groupMemberLeaveUnbindsOnlyThatMembersAccountsAndIsIdempotent() {
        enableAutoUnbind();
        settings.saveGroup(online.yudream.plugin.qqrobot.domain.GroupSettings.defaults("group-1"));
        BindingService bound = new BindingService(store, settings);
		bound.bindWithResult("123456789", "User", "Steve", "survival", "group-1", "connection-1", "milky");
		bound.bindWithResult("123456789", "User", "Alex", "creative", "group-2", "connection-2", "milky");
        bound.bind("987654321", "Admin", "Operator", "survival");
        QqBotService service = bindingBot(bound);
        PluginEvent event = leave("123456789", "group-1", "connection-1", "milky");

        service.onEvent(event);
        service.onEvent(event);
        assertFalse(bound.bySocial("123456789", 1, 20).isEmpty(), "10 分钟内不处理");
        expireLeaves();

        assertTrue(bound.bySocial("123456789", 1, 20).isEmpty());
        assertTrue(bound.find("987654321", "Operator").isPresent());
        assertEquals(1, notices.active().size());
        assertTrue(String.valueOf(notices.active().getFirst().get("message")).contains("2 个游戏账号"));
    }

    @Test
    void officialLeaveDoesNotRemoveOtherConnectionOrGroupBindings() {
        enableAutoUnbind();
        settings.saveGroup(online.yudream.plugin.qqrobot.domain.GroupSettings.defaults("group-1"));
        BindingService bound = new BindingService(store, settings);
        bound.bind("member-open", "User", "Steve", "survival", "group-1", "connection-1");
        bound.bind("member-open", "User", "Alex", "creative", "group-1", "connection-2");
        bound.bind("member-open", "User", "OtherGroup", "survival", "group-2", "connection-1");
        bound.bind("member-open", "User", "Legacy", "survival");
        bindingBot(bound).onEvent(leave("member-open", "group-1", "connection-1", "official"));
        expireLeaves();

        assertFalse(bound.find("member-open", "Steve").isPresent());
        assertTrue(bound.find("member-open", "Alex").isPresent());
        assertTrue(bound.find("member-open", "OtherGroup").isPresent());
        assertTrue(bound.find("member-open", "Legacy").isPresent());
        assertEquals(1, notices.active().size());
    }

    @Test
    void ignoresUnconfiguredDisabledAndIncompleteGroupLeaves() {
        enableAutoUnbind();
        settings.saveGroup(new online.yudream.plugin.qqrobot.domain.GroupSettings(
                "disabled", "", false, true, true, true, "", "", 16));
        BindingService bound = new BindingService(store, settings);
        bound.bind("member", "User", "Steve", "survival");
        QqBotService service = bindingBot(bound);
        for (String group : List.of("unconfigured", "disabled", "")) {
            service.onEvent(leave("member", group, "connection-1", "milky"));
        }
        settings.saveGroup(online.yudream.plugin.qqrobot.domain.GroupSettings.defaults("group-1"));
        service.onEvent(leave("", "group-1", "connection-1", "milky"));
        service.onEvent(leave("member", "group-1", "", "official"));
        expireLeaves();
        assertTrue(bound.find("member", "Steve").isPresent());
        assertTrue(notices.active().isEmpty());
    }

    @Test
    void respectsAutoUnbindAndBotSwitchesAndIgnoresBotItself() {
        settings.saveGroup(online.yudream.plugin.qqrobot.domain.GroupSettings.defaults("group-1"));
        BindingService bound = new BindingService(store, settings);
        bound.bind("member", "User", "Steve", "survival");
        bound.bind("bot-1", "Bot", "BotPlayer", "survival");
        QqBotService service = bindingBot(bound);
        var off = new LinkedHashMap<>(settings.bindSettings().toDocument());
        off.put("groupLeaveMode", "off");
        settings.saveBindSettings(BindSettings.fromDocument(off));
        service.onEvent(leave("member", "group-1", "connection-1", "milky"));
        expireLeaves();
        assertTrue(bound.find("member", "Steve").isPresent());
        enableAutoUnbind();
        service.onEvent(leave("bot-1", "group-1", "connection-1", "milky"));
        expireLeaves();
        assertTrue(bound.find("bot-1", "BotPlayer").isPresent());
        var current = settings.botSettings();
        settings.saveBotSettings(new QqBotSettings(false, current.appId(), current.appSecretRef(),
                current.webhookPath(), current.apiBase(), true, true, true,
                current.friendAddMessage(), current.groupAddMessage(), true));
        service.onEvent(leave("member", "group-1", "connection-1", "milky"));
        expireLeaves();
        assertTrue(bound.find("member", "Steve").isPresent());
        assertTrue(notices.active().isEmpty());
    }

    @Test
    void unboundQueriesExplicitlyShowUnboundId() throws Exception {
        BindingService bound = new BindingService(store, settings);
        QqBotService service = bindingBot(bound);
        for (String content : List.of("我的背包", "我的末影箱", "查询")) {
            Map<String, Object> result = service.handle(mapper.readTree("""
                    {"t":"C2C_MESSAGE_CREATE","openid":"NONE","content":"%s"}
                    """.formatted(content)));
            assertTrue(String.valueOf(result.get("reply")).contains("6 位验证码"));
        }
        assertEquals("未绑定ID", bound.describe("NONE"));
    }

    @Test
    void realPlayerCardRenderUsesActualBindingAndReflectsLeaveCleanup() throws Exception {
        enableAutoUnbind();
        settings.saveGroup(online.yudream.plugin.qqrobot.domain.GroupSettings.defaults("group-1"));
        BindingService bound = new BindingService(store, settings);
        java.util.List<String> htmls = new java.util.ArrayList<>();
        java.util.List<String> avatarPlayers = new java.util.ArrayList<>();
        RenderSupport renderer = new RenderSupport(null) {
            @Override
            public online.yudream.base.plugin.spi.system.render.PluginRenderedImage html(
                    String html, String selector, String scene) {
                assertEquals("#template-root", selector);
                htmls.add(html);
                return new online.yudream.base.plugin.spi.system.render.PluginRenderedImage(
                        "image/png", new byte[]{1}, 760, 400);
            }
        };
        AvatarService avatars = new AvatarService(false) {
            @Override public String head(String player) { avatarPlayers.add(player); return ""; }
            @Override public String body(String player) { avatarPlayers.add(player); return ""; }
        };
        TemplateService templates = new TemplateService(store, null, renderer, "/templates", avatars);
        templates.attachBindings(bound);
        templates.seedDefaults();
        var variables = Map.<String, Object>of("openid", "member", "bound", "已绑定 QQ");
        templates.render("builtin-player-card", variables);
        String missingHtml = htmls.getLast();
        assertTrue(missingHtml.contains("未绑定ID"));
        assertFalse(missingHtml.contains("已绑定 QQ"));
        assertFalse(missingHtml.contains("Steve"));
        assertFalse(missingHtml.contains("{{"));
        assertTrue(missingHtml.contains("data:image/svg+xml;base64,"));
        assertTrue(missingHtml.contains("class=\"uuid\">—</div>"));
        assertEquals(3, missingHtml.split("<b>—</b>", -1).length - 1);
        assertTrue(avatarPlayers.isEmpty(), "未绑定占位不能送到头像服务");
        assertEquals(Map.of("openid", "member", "bound", "已绑定 QQ"), variables);
        java.nio.file.Path evidence = java.nio.file.Path.of("target/verification/unbound-player-card.html");
        java.nio.file.Files.createDirectories(evidence.getParent());
        java.nio.file.Files.writeString(evidence, missingHtml);

        bound.bind("member", "User", "Steve", "survival", "group-1", "connection-1");
        templates.render("builtin-player-card", variables);
        assertTrue(htmls.getLast().contains("Steve"));
        assertTrue(htmls.getLast().contains("已绑定 QQ"));
        assertTrue(avatarPlayers.stream().allMatch("Steve"::equals));
        bindingBot(bound).onEvent(leave("member", "group-1", "connection-1", "milky"));
        expireLeaves();
        avatarPlayers.clear();
        templates.render("builtin-player-card", variables);
        assertTrue(htmls.getLast().contains("未绑定ID"));
        assertFalse(htmls.getLast().contains("Steve"));
        assertTrue(avatarPlayers.isEmpty());

        templates.render("builtin-player-card", Map.of("player", "Alex"));
        assertTrue(htmls.getLast().contains("Alex"));
        assertTrue(htmls.getLast().contains("未绑定ID"));
        for (int index = 0; index < 101; index++) {
            bound.bind("other-" + index, "Other", "Player" + index, "survival");
        }
        bound.bind("far-member", "User", "Alex", "survival");
        templates.render("builtin-player-card", Map.of("player", "alex"));
        assertTrue(htmls.getLast().contains("已绑定 QQ"), "超过首页的绑定也应正确显示");
        assertTrue(templates.cachedPreview("builtin-player-card").isEmpty());
        templates.preview("builtin-player-card");
        assertTrue(templates.cachedPreview("builtin-player-card").isPresent());
        assertTrue(htmls.getLast().contains("Steve"));
        assertTrue(htmls.getLast().contains("已绑定 QQ"));
    }

    @Test
    void multiAccountChoiceIsScopedToGroupAndThenOpensSelectedShulker() throws Exception {
        enableAutoUnbind();
        BindingService bindings = new BindingService(store, settings);
		bindings.bindWithResult("member", "User", "First", "survival", "group-a", "bot-a", "official",
                "cdb99330-7572-451f-92af-551feed60119");
		bindings.bindWithResult("member", "User", "Second", "survival", "group-a", "bot-a", "official",
                "cdb99330-7572-451f-92af-551feed60120");
        QqBotService service = bindingBot(bindings);
        java.util.List<online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest> sent = new java.util.ArrayList<>();
        var messaging = (online.yudream.base.plugin.spi.system.messaging.PluginMessagingService) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{online.yudream.base.plugin.spi.system.messaging.PluginMessagingService.class},
                (proxy, method, args) -> { sent.add((online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest) args[0]); return java.util.concurrent.CompletableFuture.completedFuture(null); });
        service.attachMessaging(messaging);
        java.util.List<String> requested = new java.util.ArrayList<>();
		service.attachBridge(new online.yudream.plugin.qqrobot.bridge.BridgeHub(settings, codes, bindings, null, null, null, null) {
            @Override public Optional<PendingRender> requestContainer(String player, String uuid, String action, int index) {
                requested.add(player + ":" + action + ":" + index);
                var result = mapper.createObjectNode().put("ok", true);
                if (index == 0 && "shulker".equals(action)) result.putArray("choices").add("建材箱 · 背包 1").add("战利品箱 · 背包 5");
                else result.put("image", "base64://AQID");
                return Optional.of(new PendingRender("request", "survival", java.util.concurrent.CompletableFuture.completedFuture(result)));
            }
        });
        service.onEvent(queryEvent("group-a", "潜影盒"));
        assertTrue(sent.getLast().content().content().contains("1. First"));
        service.onEvent(queryEvent("group-b", "2"));
        assertTrue(requested.isEmpty(), "另一个群的序号不能消费当前选择");
        service.onEvent(queryEvent("group-a", "2"));
        assertTrue(sent.getLast().content().content().contains("请选择要打开的潜影盒"));
        service.onEvent(queryEvent("group-a", "1"));
        assertEquals(List.of("Second:shulker:0", "Second:shulker:1"), requested);
        assertEquals(online.yudream.base.plugin.spi.system.messaging.PluginMessageContent.Type.IMAGE, sent.getLast().content().type());
    }

    @Test
    void reviewGroupCannotIssueBindingCodes() throws Exception {
        settings.saveGroup(new online.yudream.plugin.qqrobot.domain.GroupSettings("review", "审核群", true, false, false, false,
                "", "", 16, false, false, true, "欢迎 #mention"));
        var result = bot.handle(mapper.readTree("""
                {"t":"GROUP_AT_MESSAGE_CREATE","d":{"id":"m","content":"绑定 Steve","group_openid":"review","author":{"member_openid":"member"}}}
                """));
        assertTrue(String.valueOf(result.get("reply")).contains("该群不提供账号绑定服务"));
        assertEquals(0, codes.pendingCount());
    }

	@Test
	void qqCodeRequiresGameConfirmationAndSuccessRewardsAreIdempotentDespiteCardFailure() throws Exception {
		configureBinding(Map.of("bindSuccessCommands", List.of("give $player diamond 1"), "accountsPerSocial", 10));
		var bindings = new BindingService(store, settings);
		var frames = new java.util.ArrayList<com.fasterxml.jackson.databind.JsonNode>();
		var groups = new GroupService(settings, null) {
			@Override public java.util.concurrent.CompletableFuture<Boolean> syncCard(String connection, String group,
					String social, String card, Map<String, Object> data, BindingService records, boolean force) {
				throw new IllegalStateException("消息服务暂不可用");
			}
		};
		var hub = testHub(bindings, frames, groups);
		var code = codes.issue("Steve", "", "member", "", "group-a", "bot-a", settings.bindSettings(), "official");
		assertTrue(hub.pendingCode(code.code()).isEmpty());
		assertTrue(hub.redeem(code.code(), "other", "", "group-a", "bot-a", "official").isEmpty());
		bridgeMessage(hub, "bind.verify", "wrong-player", Map.of("player", "Alex", "code", code.code()));
		assertFalse(lastFrame(frames, "bind.result").path("data").path("success").asBoolean());
		assertEquals("wrong-player", lastFrame(frames, "bind.result").path("data").path("requestId").asText());
		assertTrue(codes.peek(code.code()).isPresent());
		bridgeMessage(hub, "bind.verify", "verify-1", Map.of("player", "Steve", "code", code.code()));
		assertTrue(bindings.find("member", "Steve").isPresent());
		assertTrue(lastFrame(frames, "bind.result").path("data").path("success").asBoolean());
		assertEquals("verify-1", lastFrame(frames, "bind.result").path("data").path("requestId").asText());
		assertTrue(codes.peek(code.code()).isEmpty());
		codes.restore(code);
		assertTrue(codes.peek(code.code()).isEmpty(), "持久化成功后的联动失败不能恢复旧码");
		bridgeMessage(hub, "bind.verify", "replay", Map.of("player", "Steve", "code", code.code()));
		assertFalse(lastFrame(frames, "bind.result").path("data").path("success").asBoolean());
		var repeat = codes.issue("Steve", "", "member", "", "group-a", "bot-a", settings.bindSettings(), "official");
		bridgeMessage(hub, "bind.verify", "idempotent", Map.of("player", "Steve", "code", repeat.code()));
		assertTrue(lastFrame(frames, "bind.result").path("data").path("success").asBoolean());
		assertEquals(1, frames.stream().filter(frame -> "command.run".equals(frame.path("type").asText())).count());
		assertEquals(1, bindings.count());
		assertEquals(1, notices.active().stream()
				.filter(notice -> String.valueOf(notice.get("message")).contains("成功联动未完成")).count());
	}

	@Test
	void admissionUsesTrustedUuidAndRejectsAgainAfterUnbind() throws Exception {
		var bindings = new BindingService(store, settings);
		var frames = new java.util.ArrayList<com.fasterxml.jackson.databind.JsonNode>();
		var hub = testHub(bindings, frames, null);
		String uuid = "51336c33-573e-495c-b04d-db1a0368abf0";
		Map<String, Object> login = Map.of("player", "Steve", "uuid", uuid, "trustedIdentity", true);
		bridgeMessage(hub, "bind.admission", "first", login);
		var denied = lastFrame(frames, "bind.admission.result").path("data");
		assertEquals("first", denied.path("requestId").asText());
		assertFalse(denied.path("allowed").asBoolean());
		var challenge = java.util.regex.Pattern.compile("(?<![0-9])[0-9]{4}(?![0-9])")
				.matcher(denied.path("message").asText());
		assertTrue(challenge.find());
		var service = bindingBot(bindings);
		service.attachBridge(hub);
		var replies = captureReplies(service);
		service.onEvent(queryEvent("group-a", challenge.group()));
		assertTrue(replies.getLast().content().content().contains("成功"));
		int sent = replies.size();
		service.onEvent(queryEvent("group-a", challenge.group()));
		assertEquals(sent, replies.size());
		service.onEvent(queryEvent("group-a", "我的绑定"));
		assertEquals("我的绑定：Steve", replies.getLast().content().content());
		service.onEvent(queryEvent("group-b", "我的绑定"));
		assertTrue(replies.getLast().content().content().contains("没有游戏绑定"));
		service.onEvent(queryEvent("group-b", "查 Steve"));
		assertEquals("角色「Steve」已绑定。", replies.getLast().content().content());
		service.onEvent(queryEvent("group-b", "背包 Steve"));
		assertTrue(replies.getLast().content().content().contains("只允许查询本人"));
		bridgeMessage(hub, "bind.admission", "second", login);
		assertTrue(lastFrame(frames, "bind.admission.result").path("data").path("allowed").asBoolean());
		bridgeMessage(hub, "bind.admission", "untrusted", Map.of("player", "Steve", "uuid", uuid, "trustedIdentity", false));
		assertFalse(lastFrame(frames, "bind.admission.result").path("data").path("allowed").asBoolean());
		bridgeMessage(hub, "bind.admission", "renamed", Map.of("player", "NewSteve", "uuid", uuid, "trustedIdentity", true));
		assertTrue(lastFrame(frames, "bind.admission.result").path("data").path("allowed").asBoolean());
		service.onEvent(queryEvent("group-a", "我的绑定"));
		assertEquals("我的绑定：NewSteve", replies.getLast().content().content());
		bridgeMessage(hub, "bind.admission", "reused", Map.of("player", "Steve", "uuid",
				java.util.UUID.randomUUID().toString(), "trustedIdentity", true));
		assertFalse(lastFrame(frames, "bind.admission.result").path("data").path("allowed").asBoolean());
		assertTrue(bindings.unbind("member", "NewSteve"));
		bridgeMessage(hub, "bind.admission", "revoked", login);
		assertFalse(lastFrame(frames, "bind.admission.result").path("data").path("allowed").asBoolean());
	}

	@Test
	void serverCodeRoutesFromQqAndReturnsCorrelatedStatusCodeAndUnlinkResults() throws Exception {
		configureBinding(Map.of("allowUnbind", true, "codeLength", 6));
		var bindings = new BindingService(store, settings);
		var frames = new java.util.ArrayList<com.fasterxml.jackson.databind.JsonNode>();
		var hub = testHub(bindings, frames, null);
		var service = bindingBot(bindings);
		var sent = captureReplies(service);
		service.attachBridge(hub);
		var player = Map.<String,Object>of("player", "Steve", "uuid", "51336c33-573e-495c-b04d-db1a0368abf0", "trustedIdentity", true);
        bridgeMessage(hub, "bind.request", "request-1", player);
		var issued = lastFrame(frames, "bind.code").path("data");
		assertEquals("request-1", issued.path("requestId").asText());
		assertTrue(issued.path("code").asText().matches("G\\d{6}"));
		service.onEvent(queryEvent("group-a", "绑定 " + issued.path("code").asText()));
		assertTrue(sent.getLast().content().content().contains("成功"));
		assertEquals("official", bindings.find("member", "Steve").orElseThrow().protocol());
		assertTrue(codes.peek(issued.path("code").asText()).isEmpty());
		bridgeMessage(hub, "bind.query", "query-1", Map.of("player", "Steve"));
		assertEquals("query-1", lastFrame(frames, "bind.status").path("data").path("requestId").asText());
		assertTrue(lastFrame(frames, "bind.status").path("data").path("bound").asBoolean());
		bridgeMessage(hub, "bind.request", "existing", Map.of("player", "Steve"));
		assertEquals("existing", lastFrame(frames, "bind.status").path("data").path("requestId").asText());
		bridgeMessage(hub, "bind.unbind", "unlink-1", Map.of("player", "Steve", "socialId", "attacker"));
		assertFalse(lastFrame(frames, "bind.result").path("data").path("success").asBoolean());
        bridgeMessage(hub, "bind.unbind", "unlink-2", player);
        assertEquals("unlink-2", lastFrame(frames, "bind.result").path("data").path("requestId").asText());
		assertEquals("unbind", lastFrame(frames, "bind.result").path("data").path("action").asText());
		assertTrue(lastFrame(frames, "bind.result").path("data").path("success").asBoolean());
		assertTrue(bindings.findByPlayer("Steve").isEmpty());
		assertEquals("Steve", lastFrame(frames, "bind.invalidated").path("data").path("player").asText());
	}

	@Test
	void multiAccountUnlinkRequiresChoiceAndCannotRemoveAnotherOfficialScope() {
		configureBinding(Map.of("allowUnbind", true, "accountsPerSocial", 10));
		var bindings = new BindingService(store, settings);
		bindings.bindWithResult("member", "", "First", "survival", "group-a", "bot-a", "official");
		bindings.bindWithResult("member", "", "Second", "survival", "group-a", "bot-a", "official");
		bindings.bindWithResult("member", "", "Other", "survival", "group-b", "bot-a", "official");
		var service = bindingBot(bindings);
		var replies = captureReplies(service);
		service.attachBridge(testHub(bindings, new java.util.ArrayList<>(), null));
		service.onEvent(queryEvent("group-a", "解绑"));
		assertTrue(replies.getLast().content().content().contains("多个游戏账号"));
		assertEquals(3, bindings.count());
		service.onEvent(queryEvent("group-a", "解绑 Other"));
		assertTrue(replies.getLast().content().content().contains("未找到"));
		assertTrue(bindings.find("member", "Other").isPresent());
		service.onEvent(queryEvent("group-a", "解绑 First"));
		assertTrue(bindings.find("member", "First").isEmpty());
		service.onEvent(queryEvent("group-a", "解绑"));
		assertTrue(bindings.find("member", "Second").isEmpty());
		assertTrue(bindings.find("member", "Other").isPresent());
	}

	@Test
	void siteSixDigitsUseHostOwnerAndOfficialC2cIsNotAGroupEvenWithChannelId() {
		settings.saveGroup(new online.yudream.plugin.qqrobot.domain.GroupSettings("member", "", true, false,
				false, false, "", "", 16));
		var bindings = new BindingService(store, settings);
		var service = bindingBot(bindings);
		var replies = captureReplies(service);
		var owners = new java.util.ArrayList<Long>();
		var identities = new java.util.ArrayList<online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity>();
		var consumed = new java.util.ArrayList<String>();
		var users = (online.yudream.base.plugin.spi.system.user.PluginUserService) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[]{online.yudream.base.plugin.spi.system.user.PluginUserService.class},
				(proxy, method, args) -> {
			if (!"bindMessagingIdentityOnce".equals(method.getName())) throw new AssertionError(method.getName());
			owners.add((Long) args[0]);
			identities.add((online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity) args[1]);
			return null;
		});
		var site = (online.yudream.base.plugin.spi.system.user.PluginQqBindingService) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[]{online.yudream.base.plugin.spi.system.user.PluginQqBindingService.class},
				(proxy, method, args) -> {
			if (!"consume".equals(method.getName())) throw new AssertionError(method.getName());
			consumed.add((String) args[0]);
			return 42L;
		});
		service.attachSiteBindings(users, site);
		service.onEvent(new PluginEvent("1", "message_receive", "milky", "member", "member", "绑定 123456", null, null,
				Map.of("protocol", "official", "identityType", "user_openid", "message_scene", "c2c"),
				"C2C_MESSAGE_CREATE", null, "bot-a", "self", "message"));
		assertEquals(List.of("123456"), consumed);
		assertEquals(List.of(42L), owners);
		assertEquals("official", identities.getFirst().protocol());
		assertEquals("user_openid", identities.getFirst().identityType());
		assertEquals("", identities.getFirst().groupOpenid());
		assertEquals("bot-a", identities.getFirst().connectionId());
		assertTrue(replies.getLast().content().content().contains("消息身份绑定成功"));
		assertEquals(0, bindings.count());
		service.onEvent(new PluginEvent("2", "message_receive", null, null, null, "123456", null, null,
				null, null, null, null, null, null));
		assertEquals(1, consumed.size(), "缺少发送者时不得消费官网验证码");
		service.onEvent(queryEvent("group-a", "绑定 玩家 123456"));
		assertEquals(1, consumed.size(), "显式玩家名不能进入官网身份码命名空间");
		assertEquals(0, codes.pendingCount());
	}

	@Test
	void onlyExplicitTrustModeCanBindANameWithoutGameProof() throws Exception {
		var bindings = new BindingService(store, settings);
		var hub = testHub(bindings, new java.util.ArrayList<>(), null);
		var service = bindingBot(bindings);
		captureReplies(service);
		service.attachBridge(hub);
		service.onEvent(queryEvent("group-a", "绑定 Steve"));
		assertTrue(bindings.findByPlayer("Steve").isEmpty());
		assertEquals(0, codes.pendingCount());
		org.junit.jupiter.api.Assertions.assertThrows(QqRobotException.class,
				() -> hub.bindTrusted("Other", "member", "group-a", "bot-a", "official"));
		configureBinding(Map.of("bindMode", BindSettings.MODE_TRUST));
		service.onEvent(queryEvent("group-a", "绑定 Alex"));
		assertEquals("member", bindings.findByPlayer("Alex").orElseThrow().socialId());
		assertEquals("official", bindings.findByPlayer("Alex").orElseThrow().protocol());
		assertEquals(0, codes.pendingCount());
	}

	private void configureBinding(Map<String, Object> changes) {
		var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
		document.putAll(changes);
		settings.saveBindSettings(BindSettings.fromDocument(document));
	}

	private java.util.List<online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest> captureReplies(QqBotService service) {
		var sent = new java.util.ArrayList<online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest>();
		service.attachMessaging((online.yudream.base.plugin.spi.system.messaging.PluginMessagingService) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[]{online.yudream.base.plugin.spi.system.messaging.PluginMessagingService.class},
				(proxy, method, args) -> {
			sent.add((online.yudream.base.plugin.spi.system.messaging.PluginMessageRequest) args[0]);
			return java.util.concurrent.CompletableFuture.completedFuture(null);
		}));
		return sent;
	}

	private online.yudream.plugin.qqrobot.bridge.BridgeHub testHub(BindingService bindings,
			List<com.fasterxml.jackson.databind.JsonNode> frames, GroupService groups) {
		var hub = new online.yudream.plugin.qqrobot.bridge.BridgeHub(settings, codes, bindings, groups, null, null,
				message -> notices.publish("info", "绑定联动", message));
		var socket = (online.yudream.base.plugin.spi.ws.PluginWsSession) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[]{online.yudream.base.plugin.spi.ws.PluginWsSession.class},
				(proxy, method, args) -> switch (method.getName()) {
					case "id" -> "session";
					case "isOpen" -> true;
					case "sendText" -> { frames.add(mapper.readTree((String) args[0])); yield null; }
					default -> null;
				});
		hub.open(socket, "survival", "Survival");
		frames.clear();
		return hub;
	}

	private void bridgeMessage(online.yudream.plugin.qqrobot.bridge.BridgeHub hub, String type,
			String requestId, Map<String, Object> data) throws Exception {
		hub.onText("session", mapper.writeValueAsString(Map.of("type", type, "requestId", requestId, "data", data)));
	}

	private static com.fasterxml.jackson.databind.JsonNode lastFrame(List<com.fasterxml.jackson.databind.JsonNode> frames, String type) {
		return frames.stream().filter(frame -> type.equals(frame.path("type").asText())).reduce((left, right) -> right).orElseThrow();
	}

    private static PluginEvent queryEvent(String group, String content) {
        return new PluginEvent("1", "message_receive", "milky", "member", group, content, null, null,
                Map.of("protocol", "official", "groupOpenid", group, "identityType", "member_openid", "appId", "app"),
                "GROUP_AT_MESSAGE_CREATE", Map.of("message_scene", "group"), "bot-a", "self", "message");
    }

    private void enableAutoUnbind() {
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.put("groupLeaveMode", "lock");
        document.put("accountsPerSocial", 10);
        settings.saveBindSettings(BindSettings.fromDocument(document));
    }

    private final GroupLeaveFixture.TestClock clock = new GroupLeaveFixture.TestClock();
    private GroupLeaveService leaves;

    private void expireLeaves() {
        clock.advance(GroupLeaveService.WAIT);
        leaves.tick();
    }

    private QqBotService bindingBot(BindingService bound) {
        var service = new QqBotService(settings, codes, notices, null, bound, name -> Optional.empty(), new QqApiClient());
        leaves = service.groupLeaves(store, clock);
        service.attachGroupLink(null, leaves, null);
        return service;
    }

    private static PluginEvent leave(String member, String group, String connection, String protocol) {
        return new PluginEvent("1", "group_member_decrease", "milky", member, group,
                null, null, null, Map.of("protocol", protocol), "group_member_decrease",
                Map.of("group_id", group, "user_id", member, "operator_id", "987654321"),
                connection, "bot-1", "event-1");
    }

    private static final class MemoryStore implements PluginDocumentStore {
        private final Map<String, Map<String, Object>> values = new LinkedHashMap<>();

        @Override
        public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            values.put(collection + "/" + id, document);
            return document;
        }

        @Override
        public Optional<Map<String, Object>> findById(String collection, String id) {
            return Optional.ofNullable(values.get(collection + "/" + id));
        }

        @Override
        public List<Map<String, Object>> findAll(String collection, int page, int size) {
            return values.entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith(collection + "/"))
                    .map(Map.Entry::getValue)
                    .skip((long) (Math.max(1, page) - 1) * size).limit(size).toList();
        }

        @Override
        public List<Map<String, Object>> findByField(String collection, String field, Object value,
                                                     int page, int size) {
            return values.entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith(collection + "/"))
                    .map(Map.Entry::getValue)
                    .filter(document -> java.util.Objects.equals(document.get(field), value))
                    .skip((long) (Math.max(1, page) - 1) * size).limit(size).toList();
        }

        @Override
        public long count(String collection) {
            return findAll(collection, 1, 100).size();
        }

        @Override
        public void delete(String collection, String id) {
            values.remove(collection + "/" + id);
        }
    }
}
