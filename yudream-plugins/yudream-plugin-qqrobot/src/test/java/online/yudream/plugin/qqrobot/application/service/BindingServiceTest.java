package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.qqrobot.domain.BindSettings;
import org.junit.jupiter.api.Test;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.system.ai.PluginAiExecutionContext;
import online.yudream.base.plugin.spi.system.ai.PluginAiToolCall;
import online.yudream.base.plugin.spi.system.ai.PluginAiToolRisk;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import online.yudream.plugin.qqrobot.interfaces.controller.MyGameAccountsController;

import java.lang.reflect.Proxy;
import java.util.Set;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BindingServiceTest {
    @Test
    void legacyBindingCanOnlyAcquireUuidThroughTheSameVerifiedOwnerAndUnlinkBlocksAutomaticRestore() {
        InMemoryDocuments documents = new InMemoryDocuments();
        BindingService service = new BindingService(documents, new SettingsService(documents));
        String uuid = "4d4aa887-c09b-49ad-9335-3afaba57afa2";
        service.bind("91000", "User", "Alex", "survival");
        assertTrue(service.findByPlayerUuid(uuid).isEmpty());
        assertThrows(QqRobotException.class,
                () -> service.bindWithResult("92000", "", "Alex", "survival", "", "", "milky", uuid));
        var identity = new PluginMessagingIdentity("milky", "qq", "91000", "", "", "");
        assertEquals(uuid, service.linkInitialProfile(identity, "Alex", uuid, "survival").orElseThrow().playerUuid());
        assertTrue(service.findByPlayerUuid(uuid).isPresent());
        assertTrue(service.unbind("91000", "Alex"));
        assertTrue(service.findByPlayerUuid(uuid).isEmpty());
        assertTrue(service.linkInitialProfile(identity, "Alex", uuid, "survival").isEmpty());
    }
    @Test
    void enforcesPerSocialLimitAndUnbind() {
        InMemoryDocuments documents = new InMemoryDocuments();
        SettingsService settings = new SettingsService(documents);
        settings.saveBindSettings(new BindSettings("dual", List.of(), 1, 5, 4, true,
                true, false, "", "numeric", "绑定", "解绑", "a", "b", "c", "d", "e", List.of()));
        BindingService service = new BindingService(documents, settings);

        service.bind("10001", "Steve", "Steve", "survival");
        QqRobotException error = assertThrows(QqRobotException.class,
                () -> service.bind("10001", "Steve", "Alex", "survival"));
        assertEquals(409, error.status());

        assertTrue(service.unbind("10001", "Steve"));
        assertFalse(service.unbind("10001", "Steve"));
        service.bind("10001", "Steve", "Alex", "survival");
        assertTrue(service.findByPlayer("alex").isPresent());
    }

    @Test
    void rejectsChineseNamesWhenConfigured() {
        InMemoryDocuments documents = new InMemoryDocuments();
        SettingsService settings = new SettingsService(documents);
        BindingService service = new BindingService(documents, settings);

        assertEquals("小明", service.bind("1", "", "小明", "survival").playerName());
        settings.saveBindSettings(BindSettings.fromDocument(Map.of("bindMode", "trust", "forbidChinese", true)));
        assertThrows(QqRobotException.class, () -> service.bind("2", "", "小红", "survival"));
    }

    @Test
    void migrationPreservesPreexistingBindingsAndRejectsConflictingAccountAsAWhole() {
        var documents = new InMemoryDocuments();
        var service = new BindingService(documents, new SettingsService(documents));
        String batch = "a".repeat(64);
        var alex = new BindingService.LegacyPlayer("Alex", "f0000001-aaaa-4123-a123-123456789abc");
        var steve = new BindingService.LegacyPlayer("Steve", "f0000002-aaaa-4123-a123-123456789abc");
        var players = List.of(alex, steve);
        service.bindWithResult("10001", "", "Steve", "", "", "", "milky", steve.uuid());
        assertEquals(Map.of("conflict", 2), service.migrateEasyBot("apply", batch, "10002", players));
        assertEquals(Map.of("ready", 1, "existing", 1), service.migrateEasyBot("plan", batch, "10001", players));
        assertEquals(1, service.count());
        assertEquals(Map.of("created", 1, "existing", 1), service.migrateEasyBot("apply", batch, "10001", players));
        assertEquals(Map.of("created", 0, "existing", 2), service.migrateEasyBot("apply", batch, "10001", players));
        assertTrue(service.owned("10001", "official", "", "").isEmpty());
        assertEquals(Map.of("removed", 1, "skipped", 1), service.migrateEasyBot("rollback", batch, "10001", players));
        assertEquals(1, service.count());
    }

    @Test
    void unbindAllRemovesEveryPlayerOwnedBySocialIdentity() {
        InMemoryDocuments documents = new InMemoryDocuments();
        SettingsService settings = new SettingsService(documents);
        settings.saveBindSettings(new BindSettings("dual", List.of(), 3, 5, 4, true,
                true, false, "", "numeric", "绑定", "解绑", "a", "b", "c", "d", "e", List.of()));
        BindingService service = new BindingService(documents, settings);

        service.bind("10001", "User", "Steve", "survival");
        service.bind("10001", "User", "Alex", "survival");

        assertEquals(2, service.unbindAll("10001").size());
        assertTrue(service.bySocial("10001", 1, 20).isEmpty());
    }

    @Test
    void unbindAllCollectsEveryHistoricalPageBeforeDeleting() {
        InMemoryDocuments documents = new InMemoryDocuments();
        BindingService service = new BindingService(documents, new SettingsService(documents));
        for (int index = 0; index < 205; index++) {
            seed(documents, "member", "Player" + index, "group", "connection");
        }
        seed(documents, "other", "Keep", "group", "connection");

        assertEquals(205, service.unbindAll("member").size());
        assertTrue(service.bySocial("member", 1, 100).isEmpty());
        assertTrue(service.find("other", "Keep").isPresent());
        assertTrue(service.unbindAll("member").isEmpty());
    }

    @Test
    void officialCleanupScansPastOtherScopesAndPreservesThem() {
        InMemoryDocuments documents = new InMemoryDocuments();
        BindingService service = new BindingService(documents, new SettingsService(documents));
        for (int index = 0; index < 105; index++) {
            seed(documents, "member", "Other" + index, "group", "other-connection");
        }
        for (int index = 0; index < 205; index++) {
            seed(documents, "member", "Target" + index, "group", "connection");
        }
        seed(documents, "member", "OtherGroup", "other-group", "connection");
        seed(documents, "member", "Legacy", "", "");

        assertEquals(205, service.unbindInGroup("member", "connection", "group").size());
        assertEquals(107, documents.count("qqrobot-binding"));
        assertTrue(service.find("member", "Other104").isPresent());
        assertTrue(service.find("member", "OtherGroup").isPresent());
        assertTrue(service.find("member", "Legacy").isPresent());
        assertFalse(service.find("member", "Target204").isPresent());
        assertTrue(service.unbindInGroup("member", "connection", "group").isEmpty());
    }

	@Test
	void personalAccountsUseAllOwnedIdentityPagesAndPreserveStringIds() {
		var documents = new InMemoryDocuments();
		var bindings = new BindingService(documents, new SettingsService(documents));
		for (int index = 0; index < 105; index++) seed(documents, "member", "Other" + index, "group", "other");
		for (int index = 0; index < 205; index++) seed(documents, "member", "Own" + index, "group", "connection");
		seed(documents, "member", "WrongGroup", "other", "connection");
		seed(documents, "member", "Unscoped", "", "");
		var ids = List.of(identity("official", "member", "group", "connection"),
				identity("official", "member", "group", "connection"));
		var calls = new ArrayList<Long>();
		var service = new MyGameAccountsService(users(Map.of(42L, ids), calls), bindings);
		var accounts = service.list(42L);
		assertEquals(205, accounts.size());
		assertTrue(accounts.contains(Map.of("player", "Own204", "serverId", "server")));
		assertEquals(List.of(42L), calls);
		assertTrue(service.list(99L).isEmpty());
		assertEquals(401, assertThrows(QqRobotException.class, () -> service.list(null)).status());
	}

	@Test
	void numericOpenidCannotCrossProtocolConnectionOrGroupAndUnlinkIsOwned() {
		var documents = new InMemoryDocuments();
		var settings = new SettingsService(documents);
		var bindings = new BindingService(documents, settings);
		bindings.bindWithResult("123456789", "", "Official", "9223372036854775807", "group", "connection", "official");
		bindings.bindWithResult("123456789", "", "Milky", "server", "other", "other", "milky");
		seed(documents, "123456789", "Legacy", "", "");
		assertTrue(bindings.owned("123456789", "official", "wrong", "group").isEmpty());
		assertTrue(bindings.owned("123456789", "official", "connection", "wrong").isEmpty());
		assertEquals(List.of("Official"), bindings.owned("123456789", "official", "connection", "group").stream()
				.map(record -> record.playerName()).toList());
		assertEquals(2, bindings.owned("123456789", "milky", null, null).size());
		assertTrue(bindings.unbindOwned("123456789", "milky", "connection", "group", "Official").isEmpty());
		assertEquals(409, assertThrows(QqRobotException.class, () -> bindings.bindWithResult(
				"123456789", "", "Official", "server", "group", "connection", "milky")).status());
		var service = new MyGameAccountsService(users(Map.of(42L,
				List.of(identity("official", "123456789", "group", "connection"))), new ArrayList<>()), bindings);
		assertEquals(List.of(Map.of("player", "Official", "serverId", "9223372036854775807")), service.list(42L));
		assertTrue(bindings.unbindOwned("123456789", "official", "connection", "group", "official").isPresent());
		assertTrue(bindings.find("123456789", "Milky").isPresent());
	}

	@Test
	void httpPrincipalAlwaysControlsOwnerEvenWithAdminAndInjectedSelectors() throws Exception {
		var documents = new InMemoryDocuments();
		seed(documents, "mine", "Mine", "", "");
		seed(documents, "other", "Other", "", "");
		var calls = new ArrayList<Long>();
		var service = new MyGameAccountsService(users(Map.of(
				42L, List.of(identity("milky", "mine", "", "")),
				99L, List.of(identity("milky", "other", "", ""))), calls),
				new BindingService(documents, new SettingsService(documents)));
		var controller = new MyGameAccountsController(service);
		for (var permissions : List.of(List.of("plugin:qqrobot:view"),
				List.of("plugin:qqrobot:view", "plugin:qqrobot:manage"), List.of("*"))) {
			var request = new PluginHttpRequest("GET", "/me/game-accounts", Map.of(),
					Map.of("userId", List.of("99"), "ownerId", List.of("99")), "{\"userId\":\"99\"}",
					new PluginPrincipal(42L, permissions));
			assertEquals(Map.of("accounts", List.of(Map.of("player", "Mine", "serverId", "server"))),
					controller.gameAccounts(request).body());
		}
		assertEquals(List.of(42L, 42L, 42L), calls);
		assertEquals(401, controller.gameAccounts(null).status());
		assertEquals(401, controller.gameAccounts(new PluginHttpRequest("GET", "/me/game-accounts",
				Map.of(), Map.of(), "", null)).status());
		assertEquals(401, controller.gameAccounts(new PluginHttpRequest("GET", "/me/game-accounts",
				Map.of(), Map.of(), "", new PluginPrincipal(null, List.of("*")))).status());
		assertEquals(List.of(42L, 42L, 42L), calls);
		var endpoint = MyGameAccountsController.class.getMethod("gameAccounts", PluginHttpRequest.class)
				.getAnnotation(PluginHttpEndpoint.class);
		assertEquals("GET", endpoint.method());
		assertEquals("/me/game-accounts", endpoint.path());
		assertEquals("plugin:qqrobot:view", endpoint.permission());
	}

	@Test
	void aiSharesPersonalQueryAndKeepsReadDescriptorAndGroupGate() {
		var documents = new InMemoryDocuments();
		seed(documents, "mine", "Mine", "", "");
		var calls = new ArrayList<Long>();
		var settings = new SettingsService(documents);
		var service = new MyGameAccountsService(users(Map.of(42L,
				List.of(identity("milky", "mine", "", ""))), calls), new BindingService(documents, settings));
		var tool = new MyGameAccountsAiTool(service, settings);
		var call = new PluginAiToolCall("qqrobot.my_accounts", Map.of("userId", "99", "ownerId", "99"));
		var execution = new PluginAiExecutionContext(42L, "qq", "connection", "", "message", "MENTION", "trace",
				List.of("plugin:qqrobot:view"));
		assertEquals(Map.of("accounts", service.list(42L)), tool.execute(execution, call).payload());
		assertEquals("denied", tool.execute(null, call).action());
		var group = new LinkedHashMap<String, Object>(online.yudream.plugin.qqrobot.domain.GroupSettings.defaults("group").toDocument());
		group.put("queryEnabled", false);
		documents.save("qqrobot-settings", "group:group", group);
		var denied = new PluginAiExecutionContext(42L, "qq", "connection", "group", "message", "MENTION", "trace", List.of("*"));
		assertEquals("denied", tool.execute(denied, call).action());
		assertEquals(List.of(42L, 42L), calls);
		assertEquals("qqrobot.my_accounts", tool.descriptor().name());
		assertEquals("查询当前登录用户绑定的游戏账号，不接受其他用户标识", tool.descriptor().description());
		assertEquals("plugin:qqrobot:view", tool.descriptor().permissionCode());
		assertEquals(PluginAiToolRisk.READ, tool.descriptor().risk());
		assertEquals(Set.of("MENTION"), tool.descriptor().allowedTriggers());
		assertFalse(tool.descriptor().requiresConfirmation());
	}

	private static PluginMessagingIdentity identity(String protocol, String social, String group, String connection) {
		return new PluginMessagingIdentity(protocol, "official".equals(protocol) ? "member_openid" : "qq",
				social, "app", group, connection);
	}

	private static PluginUserService users(Map<Long, List<PluginMessagingIdentity>> identities, List<Long> calls) {
		return (PluginUserService) Proxy.newProxyInstance(BindingServiceTest.class.getClassLoader(),
				new Class<?>[]{PluginUserService.class}, (proxy, method, args) -> {
			if (!"listMessagingIdentities".equals(method.getName())) throw new AssertionError(method.getName());
			calls.add((Long) args[0]);
			return identities.getOrDefault(args[0], List.of());
		});
	}

    @Test
    void siteAndBotShareOwnerLimitHistoryAndCooldownAcrossRestart() {
        var documents = new InMemoryDocuments();
        var settings = new SettingsService(documents);
        settings.saveBindSettings(new BindSettings("dual", List.of(), 2, 5, 4, true, true, false, "",
                "numeric", "绑定", "解绑", "a", "b", "c", "d", "e", List.of()));
        var member = identity("official", "local-member", "group", "123");
        var qq = identity("milky", "90100", "group", "321");
        var users = (PluginUserService) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginUserService.class},
                (proxy, method, args) -> switch(method.getName()) {
                    case "listMessagingIdentities" -> List.of(member, qq);
                    case "findByMessagingIdentity" -> Optional.of(new online.yudream.base.plugin.spi.system.user.PluginUserProfile(
                            42L, "test", "", "", "", "", "", "ACTIVE"));
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        var start = java.time.Instant.parse("2026-01-01T00:00:00Z");
        java.util.function.IntFunction<BindingService> day = n -> new BindingService(documents, settings, users,
                java.time.Clock.fixed(start.plus(java.time.Duration.ofDays(n)), java.time.ZoneOffset.UTC));
        String first = "00000000-0000-4000-8000-000000000001", second = "00000000-0000-4000-8000-000000000002";
        String third = "00000000-0000-4000-8000-000000000003";
        day.apply(0).bindWithResult("local-member", "", "Main", "A", "group", "123", "official", first);
        day.apply(1).bindWithResult("90100", "", "Alt", "B", "group", "321", "milky", second);
        assertThrows(QqRobotException.class, () -> day.apply(2).unbindOwned("local-member","official","123","group","Main"));
        assertThrows(QqRobotException.class, () -> day.apply(2).bindWithResult("local-member","","Alt2","A","group","123","official",third));
        assertTrue(day.apply(2).unbindOwned("90100","milky","321","group","Alt").isPresent());
        assertTrue(day.apply(2).unbindOwned("90100","milky","321","group","Alt").isEmpty());
        day.apply(2).bindWithResult("90100","","Alt","B","group","321","milky",second);
        assertTrue(day.apply(2).unlinkHistory(42L).isEmpty());
        day.apply(2).unbindOwned("90100","milky","321","group","Alt");
        day.apply(2).bindWithResult("local-member","","Alt2","A","group","123","official",third);
        assertThrows(QqRobotException.class, () -> day.apply(181).unbindOwned("local-member","official","123","group","Alt2"));
        assertTrue(day.apply(182).unbindOwned("local-member","official","123","group","Alt2").isPresent());
        assertEquals(1, day.apply(182).siteRecords(42L).size());
    }

    @Test
    void altUnbindRevokesGameLoginFirstAndFailsWholeWhenRevokeFails() {
        var documents = new InMemoryDocuments();
        var settings = new SettingsService(documents);
        settings.saveBindSettings(new BindSettings("dual", List.of(), 2, 5, 4, true, true, false, "",
                "numeric", "绑定", "解绑", "a", "b", "c", "d", "e", List.of()));
        var member = identity("official", "local-member", "group", "123");
        var qq = identity("milky", "90100", "group", "321");
        var users = (PluginUserService) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginUserService.class},
                (proxy, method, args) -> switch(method.getName()) {
                    case "listMessagingIdentities" -> List.of(member, qq);
                    case "findByMessagingIdentity" -> Optional.of(new online.yudream.base.plugin.spi.system.user.PluginUserProfile(
                            42L, "test", "", "", "", "", "", "ACTIVE"));
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        var service = new BindingService(documents, settings, users, java.time.Clock.systemUTC());
        String main = "00000000-0000-4000-8000-000000000001", alt = "00000000-0000-4000-8000-000000000002";
        service.bindWithResult("local-member", "", "Main", "A", "group", "123", "official", main);
        service.bindWithResult("90100", "", "Alt", "B", "group", "321", "milky", alt);
        List<String> revoked = new java.util.ArrayList<>();
        boolean[] fail = {true};
        service.altRevoker((owner, uuid) -> {
            if (fail[0]) throw QqRobotException.conflict("小号游戏登录停用失败，请稍后重试或联系管理员");
            revoked.add(owner + ":" + uuid);
        });

        assertThrows(QqRobotException.class, () -> service.unbindOwned("90100", "milky", "321", "group", "Alt"));
        assertEquals(2, service.siteRecords(42L).size(), "停用失败时绑定保留");
        assertTrue(service.unlinkHistory(42L).isEmpty(), "停用失败时不写冷却记录");

        fail[0] = false;
        assertTrue(service.unbindOwned("90100", "milky", "321", "group", "Alt").isPresent());
        assertEquals(1, revoked.size());
        assertTrue(revoked.getFirst().startsWith("42:"));
        assertEquals(BindingService.canonicalUuid(alt), BindingService.canonicalUuid(revoked.getFirst().substring(3)));
        assertEquals(1, service.siteRecords(42L).size());
    }

    @Test
    void adminDeleteAlsoRevokesWithoutOwner() {
        var documents = new InMemoryDocuments();
        var service = new BindingService(documents, new SettingsService(documents));
        seed(documents, "777", "SomeAlt", "group", "connection");
        List<String> revoked = new java.util.ArrayList<>();
        service.altRevoker((owner, uuid) -> revoked.add(owner + ":" + uuid));
        assertTrue(service.unbind("777", "SomeAlt"));
        assertTrue(revoked.isEmpty(), "没有 UUID 的旧绑定无游戏档案可停用");
    }

    @Test
    void groupLeaveAndLegacyCleanupRevokeAltsAndKeepBindingsWhoseRevokeFails() {
        InMemoryDocuments documents = new InMemoryDocuments();
        BindingService service = new BindingService(documents, new SettingsService(documents));
        service.bindWithResult("member", "", "AltOk", "A", "group", "connection", "milky", "00000000-0000-4000-8000-0000000000a1");
        service.bindWithResult("member", "", "AltBad", "A", "group", "connection", "milky", "00000000-0000-4000-8000-0000000000a2");
        List<String> revoked = new java.util.ArrayList<>();
        service.altRevoker((owner, uuid) -> { throw new AssertionError("批量解绑走 gameLoginRevoker（主号与小号）"); });
        service.gameLoginRevoker((owner, uuid) -> {
            if (owner != null) throw new AssertionError("批量解绑按映射归属停用");
            if (uuid.endsWith("a2")) throw QqRobotException.conflict("停用失败");
            revoked.add(uuid);
        });

        var removed = service.unbindIdentity("member", "milky", "connection", "group");

        assertEquals(List.of("AltOk"), removed.stream().map(record -> record.playerName()).toList());
        assertEquals(1, revoked.size());
        assertEquals(List.of("AltBad"), service.lastRevokeFailures().stream().map(record -> record.playerName()).toList());
        assertTrue(service.find("member", "AltBad").isPresent(), "停用失败的绑定保留");
        service.gameLoginRevoker((owner, uuid) -> revoked.add(uuid));
        assertEquals(1, service.unbindAll("member").size());
        assertEquals(2, revoked.size());
        assertTrue(service.lastRevokeFailures().isEmpty());
    }

    private static void seed(InMemoryDocuments documents, String socialId, String player,
                             String group, String connection) {
        var record = new online.yudream.plugin.qqrobot.domain.BindingRecord(
                online.yudream.plugin.qqrobot.domain.BindingRecord.key(socialId, player),
                socialId, "User", player, "server", group, connection, java.time.Instant.now());
        documents.save("qqrobot-binding", record.id(), record.toDocument());
    }

    private static final class InMemoryDocuments implements PluginDocumentStore {
        private final Map<String, Map<String, Object>> values = new LinkedHashMap<>();

        @Override
        public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            Map<String, Object> stored = new LinkedHashMap<>(document);
            stored.put("id", id);
            values.put(collection + "/" + id, stored);
            return stored;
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
                    .skip((long) (page - 1) * size).limit(size).toList();
        }

        @Override
        public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
            return values.entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith(collection + "/"))
                    .map(Map.Entry::getValue)
                    .filter(document -> java.util.Objects.equals(document.get(field), value))
                    .skip((long) (page - 1) * size).limit(size).toList();
        }

        @Override
        public long count(String collection) {
            return values.keySet().stream().filter(key -> key.startsWith(collection + "/")).count();
        }

        @Override
        public void delete(String collection, String id) {
            values.remove(collection + "/" + id);
        }
    }
}
