package online.yudream.base.plugin.skin;

import online.yudream.base.plugin.skin.api.PluginOfficialProfileSync;
import online.yudream.base.plugin.skin.application.service.MicrosoftExternalLoginProvider;
import online.yudream.base.plugin.skin.application.service.OfficialBindService;
import online.yudream.base.plugin.skin.domain.aggregate.SkinPlayer;
import online.yudream.base.plugin.skin.infrastructure.official.MicrosoftIdentityChain;
import online.yudream.base.plugin.skin.infrastructure.repository.OfficialBindDocumentRepository;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;
import online.yudream.base.plugin.spi.system.auth.PluginExternalLoginAuthorizeRequest;
import online.yudream.base.plugin.spi.system.auth.PluginExternalLoginExchangeRequest;
import online.yudream.base.plugin.spi.system.auth.PluginExternalLoginIdentity;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 微软账号登录 provider 与正版改名传播（Microsoft 官方链路全部桩化，不访问任何真实服务、不涉及真人账号）。
 */
class MicrosoftLoginProviderTest {

    private static final String OWNER = "384254690034065408";
    private static final String OTHER = "384255079223533568";
    private static final String UUID_A = "0123456789abcdef0123456789abcdef";
    private static final String HOST_STATE = "host-state-0001";

    private OfficialBindServiceTest.InMemoryDocuments store;
    private Map<String, byte[]> vault;
    private StubChain chain;
    private OfficialBindService service;
    private MicrosoftExternalLoginProvider provider;
    private final List<PluginOfficialProfileSync.OfficialProfileChange> applied = new ArrayList<>();
    private final List<String> released = new ArrayList<>();
    private String extensionConflict;
    private RuntimeException releaseFailure;
    private String linkedRole;
    private final java.util.Set<String> attachable = new java.util.HashSet<>();
    private final List<Boolean> officialRoleExistedAtRelease = new ArrayList<>();
    private String publicName;

    @BeforeEach
    void setUp() {
        store = new OfficialBindServiceTest.InMemoryDocuments();
        vault = new LinkedHashMap<>();
        PluginSecretStore secrets = new PluginSecretStore() {
            @Override
            public void put(String key, byte[] secret) {
                vault.put(key, secret);
            }

            @Override
            public Optional<byte[]> get(String key) {
                return Optional.ofNullable(vault.get(key));
            }

            @Override
            public boolean delete(String key) {
                return vault.remove(key) != null;
            }
        };
        chain = new StubChain();
        service = new OfficialBindService(new OfficialBindDocumentRepository(store),
                new YuDreamSkinRepository(store, null), secrets, () -> "https://site.yg.test") {
            @Override
            protected MicrosoftIdentityChain chain(String clientId) {
                chain.redirect = "bind";
                return chain;
            }

            @Override
            protected MicrosoftIdentityChain loginChain(String clientId) {
                chain.redirect = "login";
                return chain;
            }

            @Override
            protected Optional<String> publicProfileName(String officialUuid) {
                return Optional.ofNullable(publicName);
            }
        };
        service.bindProfileSyncs(() -> List.of(new PluginOfficialProfileSync() {
            @Override
            public Optional<String> renameConflict(OfficialProfileChange change) {
                return Optional.ofNullable(extensionConflict);
            }

            @Override
            public void apply(OfficialProfileChange change) {
                applied.add(change);
            }

            @Override
            public void released(String ownerId, String officialUuid) {
                officialRoleExistedAtRelease.add(new YuDreamSkinRepository(store, null).findPlayerByUuid(officialUuid).isPresent());
                if (releaseFailure != null) throw releaseFailure;
                released.add(ownerId + ":" + officialUuid);
            }

            @Override
            public Optional<String> linkedRoleUuid(String ownerId, String officialUuid) {
                return Optional.ofNullable(linkedRole);
            }

            @Override
            public boolean canAttach(String ownerId, String officialUuid, String roleUuid) {
                return attachable.contains(roleUuid);
            }
        }));
        provider = new MicrosoftExternalLoginProvider(service);
    }

    // ---- 开放条件 ----

    @Test
    void disabledWhenBindingDisabledOrLoginNotSwitchedOn() {
        assertFalse(provider.enabled(), "未配置正版绑定时不得出现在登录页");
        service.saveSettings(true, "client-123");
        assertFalse(provider.enabled(), "管理员未开启微软登录时不得出现");
        service.saveSettings(false, "client-123", null, true);
        assertFalse(provider.enabled(), "正版绑定关闭时登录开关无效");
        assertThrows(IllegalStateException.class,
                () -> provider.authorizationUrl(new PluginExternalLoginAuthorizeRequest("oauth2", HOST_STATE)));
        service.saveSettings(true, "client-123", null, null);
        assertTrue(provider.enabled(), "loginEnabled 传 null 保持原值");
        assertEquals("microsoft", provider.descriptor().providerCode());
        assertEquals("微软账号", provider.descriptor().displayName());
        assertEquals(List.of("oauth2"), provider.descriptor().supportedTypes());
    }

    @Test
    void disabledWithoutSiteOrigin() {
        OfficialBindService noOrigin = new OfficialBindService(new OfficialBindDocumentRepository(store),
                new YuDreamSkinRepository(store, null), new NoopSecrets(), () -> "");
        noOrigin.saveSettings(true, "client-123", null, true);
        assertFalse(new MicrosoftExternalLoginProvider(noOrigin).enabled());
    }

    @Test
    void authorizeUrlUsesPkceHostStateAndLoginRedirect() {
        enableLogin();
        String url = provider.authorizationUrl(new PluginExternalLoginAuthorizeRequest("oauth2", HOST_STATE));
        assertTrue(url.startsWith("https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize?"));
        assertTrue(url.contains("code_challenge_method=S256"));
        assertTrue(url.contains("code_challenge="));
        assertTrue(url.contains("state=" + HOST_STATE));
        assertTrue(decode(url).contains("redirect_uri=https://site.yg.test" + OfficialBindService.LOGIN_CALLBACK_PATH));
        assertTrue((doc("official_bind_states", "login:" + HOST_STATE) != null));
    }

    // ---- 已绑定 / 未绑定 / 无效回调 ----

    @Test
    void boundAccountLogsInAsBindOwnerThroughOneTimeTicket() {
        bindOfficial(UUID_A, "Notch");
        enableLogin();
        provider.authorizationUrl(new PluginExternalLoginAuthorizeRequest("oauth2", HOST_STATE));
        chain.session = session(UUID_A, "Notch");

        OfficialBindService.LoginLanding landing = service.loginCallback(HOST_STATE, "ms-code", now());

        assertEquals("login", chain.redirect, "登录回调必须使用登录专用 redirect_uri 兑换 code");
        assertTrue(landing.redirectUrl().startsWith("https://site.yg.test/external-login/callback?code="));
        assertTrue(landing.redirectUrl().contains("&state=" + HOST_STATE));
        assertTrue(landing.redirectUrl().contains("&provider=microsoft&type=oauth2"));
        String ticket = query(landing.redirectUrl(), "code");

        PluginExternalLoginIdentity identity = provider.exchange(
                new PluginExternalLoginExchangeRequest("oauth2", ticket, HOST_STATE));
        assertEquals(UUID_A, identity.socialUid());
        assertEquals(OWNER, identity.authenticatedUserId());
        assertEquals("Notch", identity.nickname());

        assertThrows(IllegalStateException.class, () -> provider.exchange(
                new PluginExternalLoginExchangeRequest("oauth2", ticket, HOST_STATE)), "票据只能使用一次");
    }

    @Test
    void ticketIsBoundToHostState() {
        bindOfficial(UUID_A, "Notch");
        enableLogin();
        provider.authorizationUrl(new PluginExternalLoginAuthorizeRequest("oauth2", HOST_STATE));
        chain.session = session(UUID_A, "Notch");
        String ticket = query(service.loginCallback(HOST_STATE, "ms-code", now()).redirectUrl(), "code");
        assertThrows(IllegalStateException.class, () -> provider.exchange(
                new PluginExternalLoginExchangeRequest("oauth2", ticket, "another-state")));
    }

    @Test
    void unboundAccountGetsChineseBindFirstErrorAndNoTicket() {
        enableLogin();
        provider.authorizationUrl(new PluginExternalLoginAuthorizeRequest("oauth2", HOST_STATE));
        chain.session = session(UUID_A, "Jeb_");
        chain.accountHint = "player@example.test";

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.loginCallback(HOST_STATE, "ms-code", now()));

        assertTrue(error.getMessage().contains("正版角色「Jeb_」尚未绑定"), error.getMessage());
        assertTrue(error.getMessage().contains("请先用账号密码登录官网"), error.getMessage());
        assertTrue(error.getMessage().contains("正版绑定"), error.getMessage());
        assertTrue(all("official_login_tickets").isEmpty());
        assertTrue(all("official_binds").isEmpty(), "不得自动建立绑定");
        assertTrue(all("players").isEmpty(), "不得自动注册角色");
    }

    @Test
    void unbindReleasesLoginIdentity() {
        bindOfficial(UUID_A, "Notch");
        enableLogin();
        service.unbind(OWNER);
        assertEquals(List.of(OWNER + ":" + UUID_A), released);
        provider.authorizationUrl(new PluginExternalLoginAuthorizeRequest("oauth2", HOST_STATE));
        chain.session = session(UUID_A, "Notch");
        assertThrows(IllegalArgumentException.class, () -> service.loginCallback(HOST_STATE, "ms-code", now()));
    }

    @Test
    void invalidOrReplayedStateFailsCleanly() {
        enableLogin();
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> service.loginCallback("never-issued", "ms-code", now()));
        assertTrue(unknown.getMessage().contains("会话无效"), unknown.getMessage());

        bindOfficial(UUID_A, "Notch");
        provider.authorizationUrl(new PluginExternalLoginAuthorizeRequest("oauth2", HOST_STATE));
        chain.session = session(UUID_A, "Notch");
        service.loginCallback(HOST_STATE, "ms-code", now());
        assertThrows(IllegalArgumentException.class, () -> service.loginCallback(HOST_STATE, "ms-code", now()),
                "同一 state 不能重放");
    }

    @Test
    void invalidCodeSurfacesMicrosoftFailureAsBusinessError() {
        enableLogin();
        provider.authorizationUrl(new PluginExternalLoginAuthorizeRequest("oauth2", HOST_STATE));
        chain.exchangeFailure = new IllegalStateException("Microsoft 令牌端点返回 400：invalid_grant");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.loginCallback(HOST_STATE, "bad-code", now()));
        assertTrue(error.getMessage().startsWith("微软账号验证失败"), error.getMessage());
    }

    @Test
    void loginRejectedWhenSwitchedOffAfterAuthorize() {
        bindOfficial(UUID_A, "Notch");
        enableLogin();
        provider.authorizationUrl(new PluginExternalLoginAuthorizeRequest("oauth2", HOST_STATE));
        service.saveSettings(true, "client-123", null, false);
        assertThrows(IllegalArgumentException.class, () -> service.loginCallback(HOST_STATE, "ms-code", now()));
    }

    // ---- 改名传播 ----

    @Test
    void loginWithRenamedOfficialAccountPropagatesNameAndKeepsUuid() {
        bindOfficial(UUID_A, "OldName");
        applied.clear();
        enableLogin();
        provider.authorizationUrl(new PluginExternalLoginAuthorizeRequest("oauth2", HOST_STATE));
        chain.session = session(UUID_A, "NewName");

        String ticket = query(service.loginCallback(HOST_STATE, "ms-code", now()).redirectUrl(), "code");

        assertEquals(1, applied.size());
        assertEquals(new PluginOfficialProfileSync.OfficialProfileChange(OWNER, UUID_A, "OldName", "NewName"),
                applied.getFirst());
        assertEquals("NewName", doc("official_binds", UUID_A).get("officialNameLast"));
        Map<String, Object> player = doc("players", UUID_A);
        assertEquals("NewName", player.get("name"));
        assertEquals(SkinPlayer.KIND_OFFICIAL, player.get("profileKind"));
        assertEquals(1, all("players").size(), "改名不得新建角色或改动 UUID");
        PluginExternalLoginIdentity identity = provider.exchange(
                new PluginExternalLoginExchangeRequest("oauth2", ticket, HOST_STATE));
        assertEquals(UUID_A, identity.socialUid());
        assertEquals("NewName", identity.nickname());
    }

    @Test
    void scheduledRefreshPropagatesRename() {
        bindOfficial(UUID_A, "OldName");
        applied.clear();
        chain.session = session(UUID_A, "Renamed");

        Map<String, Object> stats = service.syncBoundProfiles(10);

        assertEquals(1, stats.get("refreshed"));
        assertEquals(List.of(new PluginOfficialProfileSync.OfficialProfileChange(OWNER, UUID_A, "OldName", "Renamed")),
                applied);
        assertEquals("Renamed", doc("players", UUID_A).get("name"));
        assertEquals("Renamed", doc("official_binds", UUID_A).get("officialNameLast"));
    }

    @Test
    void extensionConflictFlagsAndLeavesAllNamesUntouched() {
        bindOfficial(UUID_A, "OldName");
        applied.clear();
        chain.session = session(UUID_A, "TakenName");
        extensionConflict = "正版新角色名「TakenName」已被其他玩家的游戏档案占用";

        Map<String, Object> stats = service.syncBoundProfiles(10);

        assertEquals(0, stats.get("refreshed"));
        assertTrue(applied.isEmpty(), "存在冲突时任何扩展都不得写入");
        assertEquals("OldName", doc("players", UUID_A).get("name"));
        assertEquals("OldName", doc("official_binds", UUID_A).get("officialNameLast"));
        Map<String, Object> flag = doc("official_name_conflicts", UUID_A);
        assertEquals("TakenName", flag.get("officialName"));
        assertEquals(extensionConflict, flag.get("reason"));
        @SuppressWarnings("unchecked")
        Map<String, Object> view = (Map<String, Object>) service.status(OWNER).get("bind");
        assertTrue(view.containsKey("nameConflict"));

        // 冲突解除（他人档案改名）后下一轮同步完成传播并清除标记
        extensionConflict = null;
        service.syncBoundProfiles(10);
        assertEquals("TakenName", doc("players", UUID_A).get("name"));
        assertFalse((doc("official_name_conflicts", UUID_A) != null));
    }

    @Test
    void siteNameCollisionWithOtherPlayerIsFlaggedNotOverwritten() {
        bindOfficial(UUID_A, "OldName");
        new YuDreamSkinRepository(store, null).savePlayer(new SkinPlayer("fedcba9876543210fedcba9876543210", OTHER,
                "Clash", "clash", null, null, null, 1L, SkinPlayer.KIND_OFFLINE, null));
        applied.clear();
        chain.session = session(UUID_A, "Clash");

        service.syncBoundProfiles(10);

        assertTrue(applied.isEmpty());
        assertEquals("OldName", doc("players", UUID_A).get("name"));
        assertEquals(OTHER, doc("players", "fedcba9876543210fedcba9876543210").get("ownerId"));
        assertTrue((doc("official_name_conflicts", UUID_A) != null));
    }

    @Test
    void publicProfileRefreshUsesOfficialNameNotCallerInput() {
        bindOfficial(UUID_A, "OldName");
        YuDreamSkinRepository repo = new YuDreamSkinRepository(store, null);
        repo.savePlayer(repo.findPlayerByUuid(UUID_A).orElseThrow().withTextures("skin-hash-x", null));
        applied.clear();
        publicName = "FromMojang";

        Map<String, Object> result = service.refreshFromPublicProfile(UUID_A);

        assertEquals(Boolean.TRUE, result.get("renamed"));
        assertEquals("FromMojang", result.get("name"));
        assertNull(result.get("conflict"));
        assertEquals("FromMojang", doc("players", UUID_A).get("name"));
        assertEquals("skin-hash-x", doc("players", UUID_A).get("skinHash"), "仅按 UUID 改名时不得清空现有皮肤");
        assertEquals(1, applied.size());
        // 再次刷新无变化：仍调用扩展（幂等），但不报告改名
        assertEquals(Boolean.FALSE, service.refreshFromPublicProfile(UUID_A).get("renamed"));
        assertThrows(IllegalArgumentException.class, () -> service.refreshFromPublicProfile("ffffffffffffffffffffffffffffffff"));
    }

    @Test
    void initialBindPassesPremiumUuidToExtensions() {
        bindOfficial(UUID_A, "Notch");
        assertEquals(List.of(new PluginOfficialProfileSync.OfficialProfileChange(OWNER, UUID_A, null, "Notch")), applied);
    }

    @Test
    void initialBindRejectedWhenExtensionReportsConflict() {
        extensionConflict = "正版新角色名「Notch」已被其他玩家的游戏档案占用";
        service.saveSettings(true, "client-123");
        service.start(OWNER, now());
        String state = String.valueOf(all("official_bind_states").getFirst().get("id"));
        chain.grant = new MicrosoftIdentityChain.TokenGrant("ms-at", "refresh-0");
        chain.session = session(UUID_A, "Notch");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.callback(state, "code", now()));
        assertEquals(extensionConflict, error.getMessage());
        assertTrue(all("official_binds").isEmpty());
    }

    // ---- 正版解绑：先放下游戏档案再删角色（审计 1b）----

    @Test
    void unbindReleasesGameLoginBeforeDeletingTheOfficialRole() {
        bindOfficial(UUID_A, "Notch");
        service.unbind(OWNER);
        assertEquals(List.of(true), officialRoleExistedAtRelease, "released 必须在删除官方角色之前调用");
        assertNull(doc("players", UUID_A));
        assertEquals("unbound", doc("official_binds", UUID_A).get("status"));
    }

    @Test
    void unbindIsRefusedAndNothingChangesWhenReleaseFails() {
        bindOfficial(UUID_A, "Notch");
        releaseFailure = new IllegalStateException();
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service.unbind(OWNER));
        assertTrue(error.getMessage().startsWith("解绑失败"), error.getMessage());
        assertEquals("active", doc("official_binds", UUID_A).get("status"));
        assertTrue(doc("players", UUID_A) != null, "官方角色不得在外部档案未释放时删除");
        assertTrue(vault.keySet().stream().anyMatch(key -> key.contains(UUID_A)), "续签凭据保留");
    }

    // ---- 离线角色转正版（审计 3b）----

    private static final String OFFLINE_ROLE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    private void ownOfflineRole(String name) {
        new YuDreamSkinRepository(store, null).savePlayer(new SkinPlayer(OFFLINE_ROLE, OWNER, name,
                name.toLowerCase(), "own-skin", null, null, 1L, SkinPlayer.KIND_OFFLINE, null));
    }

    @Test
    void ownOfflineRoleWithoutGameLoginGetsAnHonestMessage() {
        ownOfflineRole("Steve");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> bindOfficial(UUID_A, "Steve"));
        assertTrue(error.getMessage().contains("你名下的离线角色"), error.getMessage());
        assertFalse(error.getMessage().contains("已被现有角色占用"));
        assertTrue(all("official_binds").isEmpty());
    }

    @Test
    void ownOfflineRoleWithGameLoginConvertsWithoutADuplicateRole() {
        ownOfflineRole("Steve");
        attachable.add(OFFLINE_ROLE);
        bindOfficial(UUID_A, "Steve");

        assertEquals("active", doc("official_binds", UUID_A).get("status"));
        assertEquals(List.of(new PluginOfficialProfileSync.OfficialProfileChange(OWNER, UUID_A, null, "Steve")), applied);
        assertNull(doc("players", UUID_A), "不得另建同名官方角色");
        assertEquals("offline", doc("players", OFFLINE_ROLE).get("profileKind"));
        assertEquals("own-skin", doc("players", OFFLINE_ROLE).get("skinHash"), "保留玩家自选皮肤");
    }

    @Test
    void convertedRoleFollowsOfficialRenameAndSurvivesUnbind() {
        ownOfflineRole("Steve");
        attachable.add(OFFLINE_ROLE);
        bindOfficial(UUID_A, "Steve");
        linkedRole = OFFLINE_ROLE;
        chain.session = session(UUID_A, "Steve2");

        service.syncBoundProfiles(10);

        assertEquals("Steve2", doc("players", OFFLINE_ROLE).get("name"));
        assertNull(doc("players", UUID_A));
        service.unbind(OWNER);
        assertEquals(List.of(OWNER + ":" + UUID_A), released);
        assertEquals("Steve2", doc("players", OFFLINE_ROLE).get("name"), "解绑不删除转正版的离线角色");
    }

    @Test
    void someoneElsesRoleStillBlocksTheName() {
        new YuDreamSkinRepository(store, null).savePlayer(new SkinPlayer(OFFLINE_ROLE, OTHER, "Steve",
                "steve", null, null, null, 1L, SkinPlayer.KIND_OFFLINE, null));
        attachable.add(OFFLINE_ROLE);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> bindOfficial(UUID_A, "Steve"));
        assertTrue(error.getMessage().contains("其他玩家的角色"), error.getMessage());
    }

    // ---- helpers ----

    private void enableLogin() {
        service.saveSettings(true, "client-123", null, true);
        assertTrue(provider.enabled());
    }

    private void bindOfficial(String uuid, String name) {
        service.saveSettings(true, "client-123");
        service.start(OWNER, now());
        String state = all("official_bind_states").stream()
                .filter(document -> !String.valueOf(document.get("id")).startsWith("login:"))
                .filter(document -> ((Number) document.get("consumed")).longValue() == 0L)
                .map(document -> String.valueOf(document.get("id"))).findFirst().orElseThrow();
        chain.grant = new MicrosoftIdentityChain.TokenGrant("ms-at", "refresh-0");
        chain.session = session(uuid, name);
        service.callback(state, "bind-code", now());
    }

    private static MicrosoftIdentityChain.OfficialSession session(String uuid, String name) {
        return new MicrosoftIdentityChain.OfficialSession("mc-at", Long.MAX_VALUE,
                new MicrosoftIdentityChain.OfficialProfile(uuid, name, null, null));
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private Map<String, Object> doc(String collection, String id) {
        return store.findById(collection, id).orElse(null);
    }

    private List<Map<String, Object>> all(String collection) {
        return store.findAll(collection, 1, 1000);
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String query(String url, String key) {
        for (String part : url.substring(url.indexOf('?') + 1).split("&")) {
            if (part.startsWith(key + "=")) {
                return decode(part.substring(key.length() + 1));
            }
        }
        throw new AssertionError("missing " + key);
    }

    private static final class NoopSecrets implements PluginSecretStore {
        @Override
        public void put(String key, byte[] secret) {
        }

        @Override
        public Optional<byte[]> get(String key) {
            return Optional.empty();
        }

        @Override
        public boolean delete(String key) {
            return false;
        }
    }

    /** Microsoft 链路桩：authorizeUrl 走真实实现（验证 PKCE 参数），code 兑换与 Xbox/Minecraft 段返回预设结果。 */
    private static final class StubChain extends MicrosoftIdentityChain {
        String redirect = "";
        TokenGrant grant = new TokenGrant("ms-at", "refresh-login");
        OfficialSession session;
        String accountHint;
        RuntimeException exchangeFailure;

        StubChain() {
            super("client-123", "https://site.yg.test" + OfficialBindService.LOGIN_CALLBACK_PATH,
                    (url, method, headers, body) -> new HttpExchange.Response(500, "{}"));
        }

        @Override
        public TokenGrant exchangeCode(String code, String codeVerifier) {
            if (exchangeFailure != null) {
                throw exchangeFailure;
            }
            if (codeVerifier == null || codeVerifier.length() < 64) {
                throw new IllegalStateException("verifier missing");
            }
            return new TokenGrant(grant.accessToken(), grant.refreshToken(), accountHint);
        }

        @Override
        public TokenGrant refresh(String refreshToken) {
            return grant;
        }

        @Override
        public OfficialSession login(TokenGrant tokenGrant) {
            return session;
        }
    }
}
