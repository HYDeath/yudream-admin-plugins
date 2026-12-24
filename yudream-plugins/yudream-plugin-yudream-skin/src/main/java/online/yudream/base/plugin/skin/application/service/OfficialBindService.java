package online.yudream.base.plugin.skin.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import online.yudream.base.plugin.skin.api.PluginOfficialProfileSync;
import online.yudream.base.plugin.skin.domain.aggregate.OfficialBind;
import online.yudream.base.plugin.skin.domain.aggregate.SkinPlayer;
import online.yudream.base.plugin.skin.infrastructure.official.MicrosoftIdentityChain;
import online.yudream.base.plugin.skin.infrastructure.repository.OfficialBindDocumentRepository;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;
import online.yudream.base.plugin.skin.infrastructure.support.JsonSupport;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 正版账号绑定（所有权经 Microsoft OAuth → Xbox → Minecraft 链验证，绝不接受手填 UUID）。
 * 自带续签：offline_access 的 refresh_token 加密存 SecretStore，站点可静默重签官方会话
 * （正版会话直通：玩家用官方 access_token 走原版登录路径，角色名即正版名，可进纯正版在线服）。
 */
public class OfficialBindService {

    public static final String SECRET_PREFIX = "official-bind:";
    public static final String SECRET_SUFFIX = ":refresh";
    /** 启动器推送会话（launcher-session 通道）的直通凭据。 */
    public static final String SESSION_SECRET_SUFFIX = ":session";
    /** Azure 机密客户端凭据（可选）：仅存 SecretStore，绝不落文档库。 */
    public static final String AZURE_SECRET_KEY = "official-bind:azure:client-secret";
    /** 验证方式：网页 Microsoft OAuth（refresh_token 自带续签）。 */
    public static final String METHOD_MICROSOFT_OAUTH = "microsoft-oauth";
    /** 验证方式：启动器推送 Minecraft 会话（续签依赖启动器重新登录推送）。 */
    public static final String METHOD_LAUNCHER_SESSION = "launcher-session";
    /** 启动器未声明 expiresAt 时的兜底会话时长（官方 access_token 实际约 24h）。 */
    private static final long LAUNCHER_SESSION_TTL = 24 * 60 * 60_000L;
    private static final long STATE_TTL = 10 * 60_000L;
    private static final long REBIND_COOLDOWN = 72 * 60 * 60_000L;
    /** Microsoft 登录 state 文档前缀（与绑定 state 共用集合，键 = 前缀 + 宿主 state）。 */
    static final String LOGIN_STATE_PREFIX = "login:";
    private static final long LOGIN_TICKET_TTL = 2 * 60_000L;
    public static final String LOGIN_CALLBACK_PATH = "/api/plugins/yudream-skin/official-login/callback";
    public static final String BIND_CALLBACK_PATH = "/api/plugins/yudream-skin/official-bind/callback";

    private final OfficialBindDocumentRepository binds;
    private final YuDreamSkinRepository players;
    private final PluginSecretStore secrets;
    private final java.util.function.Supplier<String> redirectOrigin;
    private final online.yudream.base.plugin.skin.infrastructure.official.OfficialTextureImporter textureImporter;
    // All binding mutations and refreshes share the service monitor. No per-UUID lock registry.
    private String syncCursor = "";
    /** 宿主高频读取 enabled()：设置快照缓存在内存，保存设置时刷新。 */
    private volatile Map<String, Object> settingsSnapshot;
    /** 正版档案同步扩展（registration-provision / account-identity 等；可空列表）。 */
    private volatile java.util.function.Supplier<List<PluginOfficialProfileSync>> profileSyncs = List::of;

    public OfficialBindService(OfficialBindDocumentRepository binds, YuDreamSkinRepository players,
                               PluginSecretStore secrets, java.util.function.Supplier<String> redirectOrigin) {
        this.binds = binds;
        this.players = players;
        this.secrets = secrets;
        this.redirectOrigin = redirectOrigin;
        this.textureImporter = new online.yudream.base.plugin.skin.infrastructure.official.OfficialTextureImporter(players);
    }

    public void bindProfileSyncs(java.util.function.Supplier<List<PluginOfficialProfileSync>> supplier) {
        this.profileSyncs = supplier == null ? List::of : supplier;
    }

    /** 正版绑定会新增一个角色时的名额核对；由 YuDreamSkinAppService 装配，与普通创建共用同一把锁。 */
    private volatile java.util.function.Consumer<String> gameIdSlotCheck = ownerId -> { };
    private volatile java.util.function.BiConsumer<String, Runnable> gameIdSlot = (ownerId, save) -> save.run();

    void bindGameIdSlots(java.util.function.Consumer<String> check, java.util.function.BiConsumer<String, Runnable> slot) {
        this.gameIdSlotCheck = check;
        this.gameIdSlot = slot;
    }

    public synchronized Map<String, Object> settings() {
        Map<String, Object> raw = binds.settings();
        settingsSnapshot = Map.copyOf(raw);
        Map<String, Object> body = new LinkedHashMap<>(raw);
        body.put("redirectUri", redirectUriOrNull());
        body.put("loginRedirectUri", loginRedirectUriOrNull());
        body.put("loginActive", loginActive());
        body.put("clientSecretConfigured", configuredClientSecret() != null);
        return body;
    }

    public Map<String, Object> saveSettings(boolean enabled, String clientId) {
        return saveSettings(enabled, clientId, null);
    }

    public Map<String, Object> saveSettings(boolean enabled, String clientId, String clientSecret) {
        return saveSettings(enabled, clientId, clientSecret, null);
    }

    /**
     * clientSecret 仅在传入非空值时更新；留空表示保持现有凭据不变。
     * loginEnabled 为 null 时保持原值：Microsoft 登录需要管理员在 Azure 登记登录回调地址后显式开启。
     */
    public synchronized Map<String, Object> saveSettings(boolean enabled, String clientId, String clientSecret,
                                                         Boolean loginEnabled) {
        if (enabled && (clientId == null || clientId.isBlank())) {
            throw new IllegalArgumentException("启用正版绑定必须先填写 Azure 应用 client_id（public client + PKCE）");
        }
        String normalizedClientId = clientId == null ? "" : clientId.trim();
        if (!normalizedClientId.equals(binds.settings().get("clientId"))
                && binds.findActiveBinds().stream().anyMatch(bind ->
                    METHOD_MICROSOFT_OAUTH.equals(bind.verificationMethod()))) {
            throw new IllegalArgumentException("现有 Microsoft OAuth 绑定仍属于当前 Azure client_id，请先解绑再更换应用");
        }
        if (enabled) {
            assertSecretStoreWritable();
        }
        if (clientSecret != null && !clientSecret.isBlank()) {
            assertSecretStoreWritable();
            safeStore(AZURE_SECRET_KEY, clientSecret.trim().getBytes(StandardCharsets.UTF_8));
        }
        binds.saveSettings(enabled, clientId, loginEnabled);
        return settings();
    }

    /**
     * Microsoft 登录是否可用（宿主 enabled() 高频调用：只读内存快照与本地设置，不做网络 IO）。
     * 需同时满足：正版绑定已启用、已配置 Azure client_id、管理员开启了 Microsoft 登录、站点对外地址已配置。
     */
    public boolean loginActive() {
        Map<String, Object> current = settingsSnapshot;
        if (current == null) {
            try {
                current = Map.copyOf(binds.settings());
                settingsSnapshot = current;
            } catch (RuntimeException e) {
                return false;
            }
        }
        Object clientId = current.get("clientId");
        return Boolean.TRUE.equals(current.get("enabled"))
                && Boolean.TRUE.equals(current.get("loginEnabled"))
                && clientId != null && !String.valueOf(clientId).isBlank()
                && loginRedirectUriOrNull() != null;
    }

    private String loginRedirectUriOrNull() {
        String origin = redirectOrigin.get();
        return origin == null || origin.isBlank() ? null : origin + LOGIN_CALLBACK_PATH;
    }

    /** 站点实际发送给 Microsoft 的回调地址；origin 未配置时为空。 */
    private String redirectUriOrNull() {
        String origin = redirectOrigin.get();
        if (origin == null || origin.isBlank()) {
            return null;
        }
        return origin + BIND_CALLBACK_PATH;
    }

    /** 发起绑定：安全校验 → 生成 state/verifier → 返回官方授权页 URL。 */
    public synchronized Map<String, Object> start(String ownerId, long now) {
        Map<String, Object> settings = binds.settings();
        if (!Boolean.TRUE.equals(settings.get("enabled"))) {
            throw new IllegalArgumentException("正版绑定未开放（管理面未启用或未配置 Azure 应用）");
        }
        String clientId = String.valueOf(settings.get("clientId"));
        boolean hasActiveBind = binds.findBindsByOwner(ownerId).stream()
                .anyMatch(bind -> OfficialBind.STATUS_ACTIVE.equals(bind.status()));
        if (hasActiveBind) {
            throw new IllegalArgumentException("已存在生效中的正版绑定，请先解绑");
        }
        String state = randomHex(16);
        String verifier = randomHex(48);
        String challenge = base64Url(claimSha256(verifier.getBytes(StandardCharsets.UTF_8)));
        binds.saveState(state, ownerId, verifier, now + STATE_TTL, clientId);
        MicrosoftIdentityChain chain = chain(clientId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("authorizeUrl", chain.authorizeUrl(state, challenge));
        body.put("expiresAt", now + STATE_TTL);
        return body;
    }

    /** 官方回调（公开端点）：一次性 state 兑换 code → 全链验证 → 落绑定与官方角色。 */
    public synchronized Map<String, Object> callback(String state, String code, long now) {
        Map<String, Object> settings = binds.settings();
        if (!Boolean.TRUE.equals(settings.get("enabled"))) {
            throw new IllegalArgumentException("正版绑定未开放");
        }
        MicrosoftIdentityChain chain = chain(String.valueOf(settings.get("clientId")));
        Optional<Map<String, Object>> stateDoc = binds.consumeState(state == null ? "" : state, now);
        if (stateDoc.isEmpty()) {
            throw new IllegalArgumentException("绑定会话无效、已过期或已被使用");
        }
        Object stateClientId = stateDoc.get().get("clientId");
        if (stateClientId != null && !stateClientId.equals(settings.get("clientId"))) {
            throw new IllegalArgumentException("Azure 应用已更换，请重新发起正版绑定");
        }
        String ownerId = String.valueOf(stateDoc.get().get("ownerId"));
        String verifier = String.valueOf(stateDoc.get().get("codeVerifier"));
        MicrosoftIdentityChain.TokenGrant grant = chain.exchangeCode(code, verifier);
        MicrosoftIdentityChain.OfficialSession session = chainLogin(chain, grant);
        Map<String, Object> body = completeBind(ownerId, session, grant.refreshToken(), chain, now);
        if (grant.accountHint() != null && !grant.accountHint().isBlank()) {
            body.put("msAccount", grant.accountHint());
        }
        return body;
    }

    private Map<String, Object> completeBind(String ownerId, MicrosoftIdentityChain.OfficialSession session,
                                             String refreshToken, MicrosoftIdentityChain chain, long now) {
        MicrosoftIdentityChain.OfficialProfile profile = session.profile();
        String officialUuid = profile.id();
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalArgumentException("Microsoft 未返回 refresh_token，无法启用自带续签；请确认 Azure 应用允许 offline_access 后重试");
        }
        if (binds.findBindsByOwner(ownerId).stream()
                .anyMatch(bind -> OfficialBind.STATUS_ACTIVE.equals(bind.status()))) {
            throw new IllegalArgumentException("已存在生效中的正版绑定，请先解绑");
        }
        assertOfficialBindAvailable(ownerId, profile, now);
        // 先探测安全存储可用性，避免创建官方角色后才发现无法续签。
        assertSecretStoreWritable();
        requireNoConflict(syncVerifiedProfile(ownerId, null, profile, now));
        safeStore(SECRET_PREFIX + officialUuid + SECRET_SUFFIX, refreshToken.getBytes(StandardCharsets.UTF_8));
        binds.saveBind(new OfficialBind(officialUuid, ownerId, profile.name(), METHOD_MICROSOFT_OAUTH,
                null, true, OfficialBind.STATUS_ACTIVE, now, now, null));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("bind", bindView(binds.findBindByUuid(officialUuid).orElseThrow()));
        return body;
    }

    /**
     * 启动器推送式正版绑定/会话续推：站点以 Minecraft access_token 直连官方 profile 完成
     * 所有权验证（404 = 无 Java profile，手填 UUID 不可达），冲突裁决与网页流程一致。
     * 已有生效绑定且官方 UUID 一致时视为会话续推（刷新直通会话与角色名快照），不一致拒绝；
     * 会话凭据入 SecretStore，续签依赖启动器重新登录推送（本通道无 Microsoft refresh_token）。
     */
    public synchronized Map<String, Object> bindOfficialFromLauncher(String ownerId, String accessToken, Long expiresAt) {
        Map<String, Object> settings = binds.settings();
        if (!Boolean.TRUE.equals(settings.get("enabled"))) {
            throw new IllegalArgumentException("正版绑定未开放（管理面未启用）");
        }
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalArgumentException("缺少 Minecraft access_token");
        }
        MicrosoftIdentityChain.OfficialProfile profile;
        try {
            profile = verifiedProfile(accessToken.trim());
        } catch (IllegalStateException error) {
            // 验证失败（无 Java profile / 官方侧拒绝 / 网络异常）对启动器同为业务可重试
            throw new IllegalArgumentException(online.yudream.base.plugin.skin.infrastructure.official.ErrorText.message(error), error);
        }
        long now = System.currentTimeMillis();
        long expires = expiresAt == null || expiresAt <= 0 ? now + LAUNCHER_SESSION_TTL : expiresAt;
        if (expires <= now) {
            throw new IllegalArgumentException("推送的官方会话已过期，请在启动器中重新登录后重试");
        }
        Optional<OfficialBind> active = binds.findBindsByOwner(ownerId).stream()
                .filter(bind -> OfficialBind.STATUS_ACTIVE.equals(bind.status()))
                .findFirst();
        OfficialBind saved;
        if (active.isPresent()) {
            OfficialBind bind = active.get();
            if (!bind.officialUuid().equalsIgnoreCase(profile.id())) {
                throw new IllegalArgumentException("已存在生效中的正版绑定（"
                        + bind.officialNameLast() + "），请先解绑后再绑定其他账号");
            }
            assertOfficialUuidAvailable(ownerId, profile, now);
            assertSecretStoreWritable();
            storeLauncherSession(profile.id(), accessToken.trim(), expires);
            saved = propagateToBind(bind, profile, now, bind.msRefreshStored());
        } else {
            assertOfficialBindAvailable(ownerId, profile, now);
            assertSecretStoreWritable();
            requireNoConflict(syncVerifiedProfile(ownerId, null, profile, now));
            storeLauncherSession(profile.id(), accessToken.trim(), expires);
            saved = binds.saveBind(new OfficialBind(profile.id(), ownerId, profile.name(), METHOD_LAUNCHER_SESSION,
                    null, false, OfficialBind.STATUS_ACTIVE, now, now, null));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("bind", bindView(saved));
        body.put("profile", Map.of("id", profile.id(), "name", profile.name()));
        return body;
    }

    public synchronized Map<String, Object> status(String ownerId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("settingsEnabled", Boolean.TRUE.equals(binds.settings().get("enabled")));
        binds.findBindsByOwner(ownerId).stream()
                .filter(bind -> OfficialBind.STATUS_ACTIVE.equals(bind.status()))
                .findFirst()
                .ifPresentOrElse(
                        bind -> body.put("bind", bindView(bind)),
                        () -> body.put("bind", null));
        return body;
    }

    /** 解绑：删除续签凭据、释放官方 UUID 角色和默认角色引用；纹理资产仍按内容寻址保留。 */
    public synchronized void unbind(String ownerId) {
        binds.findBindsByOwner(ownerId).stream()
                .filter(bind -> OfficialBind.STATUS_ACTIVE.equals(bind.status()))
                .forEach(bind -> {
                    // 先让游戏登录档案放下正版身份（清 premiumId / 停用官方角色档案）；失败时整次解绑不生效，
                    // 不能先删皮肤角色、留下仍按正版进服的游戏档案（旧系统「解绑后登录档案残留」）。
                    releaseExtensions(bind);
                    safeDeleteSecret(SECRET_PREFIX + bind.officialUuid() + SECRET_SUFFIX);
                    safeDeleteSecret(SECRET_PREFIX + bind.officialUuid() + SESSION_SECRET_SUFFIX);
                    players.findPlayerByUuid(bind.officialUuid())
                            .filter(player -> ownerId.equals(player.ownerId())
                                    && SkinPlayer.KIND_OFFICIAL.equals(player.profileKind()))
                            .ifPresent(player -> {
                                players.findDefaultPlayerUuid(ownerId)
                                        .filter(uuid -> uuid.equalsIgnoreCase(player.uuid()))
                                        .ifPresent(ignored -> players.saveDefaultPlayerUuid(ownerId, null));
                                players.deletePlayer(player.uuid());
                            });
                    binds.saveBind(new OfficialBind(bind.officialUuid(), bind.ownerId(), bind.officialNameLast(),
                            bind.verificationMethod(), bind.xuid(), false, OfficialBind.STATUS_UNBOUND,
                            bind.verifiedAt(), bind.createdAt(), System.currentTimeMillis()));
                    binds.clearNameConflict(bind.officialUuid());
                });
    }

    /** 正版会话直通（自带续签）：用 SecretStore 的 refresh token 静默重领官方 access_token。 */
    public synchronized Map<String, Object> mintOfficialSession(String ownerId) {
        OfficialBind bind = binds.findBindsByOwner(ownerId).stream()
                .filter(item -> OfficialBind.STATUS_ACTIVE.equals(item.status()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("尚未绑定正版账号"));
        if (METHOD_LAUNCHER_SESSION.equals(bind.verificationMethod())) {
            return mintLauncherSession(bind);
        }
        Map<String, Object> settings = binds.settings();
        MicrosoftIdentityChain chain = chain(String.valueOf(settings.get("clientId")));
        String refreshToken = safeStore(SECRET_PREFIX + bind.officialUuid() + SECRET_SUFFIX)
                .map(bytes -> new String(bytes, StandardCharsets.UTF_8))
                .orElseThrow(() -> new IllegalArgumentException("续签凭据缺失，请重新发起一次正版绑定"));
        MicrosoftIdentityChain.TokenGrant grant = refreshAndPersist(chain, bind, refreshToken);
        MicrosoftIdentityChain.OfficialSession session = chainLogin(chain, grant);
        if (!bind.officialUuid().equalsIgnoreCase(session.profile().id())) {
            disableBindingAndReleasePlayer(bind);
            throw new IllegalArgumentException("续签账号与已绑定正版角色不一致，已停用绑定，请重新授权");
        }
        assertOfficialUuidAvailable(ownerId, session.profile(), System.currentTimeMillis());
        propagateQuietly(bind, session.profile(), System.currentTimeMillis(), true);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("accountKind", "microsoft-java");
        body.put("minecraftAccessToken", session.accessToken());
        body.put("expiresAt", session.expiresAt());
        body.put("profile", Map.of("id", session.profile().id(), "name", session.profile().name()));
        if (grant.accountHint() != null && !grant.accountHint().isBlank()) {
            body.put("msAccount", grant.accountHint());
        }
        return body;
    }

    /**
     * 后台定时同步：刷新生效中绑定的官方档案，修正角色名与皮肤漂移（玩家在官方侧改名/换肤）。
     * 单条失败不影响其余绑定，返回本轮统计。
     */
    public synchronized Map<String, Object> syncBoundProfiles(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("同步数量必须大于零");
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        if (!Boolean.TRUE.equals(binds.settings().get("enabled"))) {
            stats.put("skipped", true);
            stats.put("scanned", 0);
            stats.put("refreshed", 0);
            stats.put("failed", 0);
            return stats;
        }
        int scanned = 0;
        int refreshed = 0;
        int failed = 0;
        var active = binds.findActiveBinds().stream()
                .sorted(java.util.Comparator.comparing(OfficialBind::officialUuid)).toList();
        String cursor = syncCursor;
        var ordered = java.util.stream.Stream.concat(
                active.stream().filter(bind -> bind.officialUuid().compareTo(cursor) > 0),
                active.stream().filter(bind -> bind.officialUuid().compareTo(cursor) <= 0)).toList();
        for (OfficialBind bind : ordered) {
            if (scanned >= Math.min(limit, 200) || Thread.currentThread().isInterrupted()) {
                break;
            }
            syncCursor = bind.officialUuid();
            scanned++;
            try {
                if (refreshBoundProfile(bind)) {
                    refreshed++;
                }
            } catch (RuntimeException ignored) {
                failed++;
            }
        }
        stats.put("skipped", false);
        stats.put("scanned", scanned);
        stats.put("refreshed", refreshed);
        stats.put("failed", failed);
        return stats;
    }

    /** 刷新单条绑定：令牌轮换写回 SecretStore，官方 UUID 不一致时停用绑定。 */
    private boolean refreshBoundProfile(OfficialBind bind) {
        if (METHOD_LAUNCHER_SESSION.equals(bind.verificationMethod())) {
            Map<String, Object> session = mintLauncherSession(bind);
            MicrosoftIdentityChain.OfficialProfile profile = verifiedProfile(
                    String.valueOf(session.get("minecraftAccessToken")));
            if (!bind.officialUuid().equalsIgnoreCase(profile.id())) {
                disableBindingAndReleasePlayer(bind);
                return false;
            }
            assertOfficialUuidAvailable(bind.ownerId(), profile, System.currentTimeMillis());
            return propagateRefresh(bind, profile, System.currentTimeMillis(), bind.msRefreshStored());
        }
        if (!METHOD_MICROSOFT_OAUTH.equals(bind.verificationMethod()) || !bind.msRefreshStored()) {
            return false;
        }
        String refreshToken = safeStore(SECRET_PREFIX + bind.officialUuid() + SECRET_SUFFIX)
                .map(bytes -> new String(bytes, StandardCharsets.UTF_8))
                .orElse(null);
        if (refreshToken == null || refreshToken.isBlank()) {
            return false;
        }
        MicrosoftIdentityChain chain = chain(String.valueOf(binds.settings().get("clientId")));
        MicrosoftIdentityChain.TokenGrant grant = refreshAndPersist(chain, bind, refreshToken);
        MicrosoftIdentityChain.OfficialSession session = chainLogin(chain, grant);
        long now = System.currentTimeMillis();
        if (!bind.officialUuid().equalsIgnoreCase(session.profile().id())) {
            disableBindingAndReleasePlayer(bind);
            return false;
        }
        assertOfficialUuidAvailable(bind.ownerId(), session.profile(), now);
        return propagateRefresh(bind, session.profile(), now, true);
    }

    private MicrosoftIdentityChain.TokenGrant refreshAndPersist(MicrosoftIdentityChain chain,
                                                                OfficialBind bind, String refreshToken) {
        MicrosoftIdentityChain.TokenGrant grant = chain.refresh(refreshToken);
        // Rotation must survive a later Xbox/profile/import failure.
        if (grant.refreshToken() != null && !grant.refreshToken().isBlank()) {
            safeStore(SECRET_PREFIX + bind.officialUuid() + SECRET_SUFFIX,
                    grant.refreshToken().getBytes(StandardCharsets.UTF_8));
        }
        return grant;
    }

    /** 启动器推送会话的所有权验证：access_token 直连官方 profile（404 = 无 Java profile）。 */
    protected MicrosoftIdentityChain.OfficialProfile verifiedProfile(String accessToken) {
        return new MicrosoftIdentityChain("", "", null, new DefaultHttpExchange()).fetchProfile(accessToken);
    }

    private void storeLauncherSession(String officialUuid, String accessToken, long expiresAt) {
        safeStore(SECRET_PREFIX + officialUuid + SESSION_SECRET_SUFFIX, JsonSupport.write(
                Map.of("accessToken", accessToken, "expiresAt", expiresAt)).getBytes(StandardCharsets.UTF_8));
    }

    /** launcher-session 通道直通：直接发放推送的官方会话；过期/缺失时要求启动器重新登录推送。 */
    private Map<String, Object> mintLauncherSession(OfficialBind bind) {
        byte[] raw = safeStore(SECRET_PREFIX + bind.officialUuid() + SESSION_SECRET_SUFFIX)
                .orElseThrow(() -> new IllegalArgumentException("官方会话凭据缺失，请在启动器中登录一次后重新推送"));
        JsonNode session = OfficialBindDocumentRepository.parse(new String(raw, StandardCharsets.UTF_8));
        String accessToken = session.path("accessToken").asText(null);
        long expiresAt = session.path("expiresAt").asLong(0L);
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalArgumentException("官方会话凭据缺失，请在启动器中登录一次后重新推送");
        }
        if (expiresAt <= System.currentTimeMillis()) {
            throw new IllegalArgumentException("官方会话已过期，请打开启动器完成一次登录以自动续签");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("accountKind", "microsoft-java");
        body.put("minecraftAccessToken", accessToken);
        body.put("expiresAt", expiresAt);
        body.put("profile", Map.of("id", bind.officialUuid(), "name", bind.officialNameLast()));
        return body;
    }

    /** 链路失败时把完成授权的 Microsoft 账号带入错误信息，便于识别「选错账号」。 */
    private MicrosoftIdentityChain.OfficialSession chainLogin(MicrosoftIdentityChain chain,
                                                              MicrosoftIdentityChain.TokenGrant grant) {
        try {
            return chain.login(grant);
        } catch (RuntimeException e) {
            String hint = grant.accountHint();
            String detail = online.yudream.base.plugin.skin.infrastructure.official.ErrorText.message(e);
            throw new IllegalStateException(hint == null || hint.isBlank() ? detail
                    : detail + "（本次完成授权的 Microsoft 账号：" + hint + "，请核对该账号是否持有 Java 版）", e);
        }
    }

    private void disableBindingAndReleasePlayer(OfficialBind bind) {
        boolean released;
        try {
            releaseExtensions(bind);
            released = true;
        } catch (IllegalStateException failure) {
            // 系统停用不能因外部失败而保留生效绑定；但保留官方皮肤角色，游戏登录守卫继续阻止释放角色名，由管理员核对。
            released = false;
            System.getLogger(OfficialBindService.class.getName()).log(System.Logger.Level.WARNING,
                    "Official release deferred for {0}: {1}", bind.officialUuid(), failure.getMessage());
        }
        final boolean releaseDone = released;
        safeDeleteSecret(SECRET_PREFIX + bind.officialUuid() + SECRET_SUFFIX);
        safeDeleteSecret(SECRET_PREFIX + bind.officialUuid() + SESSION_SECRET_SUFFIX);
        players.findPlayerByUuid(bind.officialUuid())
                .filter(player -> releaseDone)
                .filter(player -> bind.ownerId().equals(player.ownerId())
                        && SkinPlayer.KIND_OFFICIAL.equals(player.profileKind()))
                .ifPresent(player -> {
                    players.findDefaultPlayerUuid(bind.ownerId())
                            .filter(uuid -> uuid.equalsIgnoreCase(player.uuid()))
                            .ifPresent(ignored -> players.saveDefaultPlayerUuid(bind.ownerId(), null));
                    players.deletePlayer(player.uuid());
                });
        binds.saveBind(new OfficialBind(bind.officialUuid(), bind.ownerId(), bind.officialNameLast(),
                bind.verificationMethod(), bind.xuid(), false, OfficialBind.STATUS_UNBOUND,
                bind.verifiedAt(), bind.createdAt(), System.currentTimeMillis()));
        binds.clearNameConflict(bind.officialUuid());
    }

    /**
     * 所有权验证后的冲突裁决：任何已有离线角色/他人角色都不可被正版绑定覆盖；
     * 同一 owner 的同 UUID 官方角色仅允许原位刷新。
     */
    private void assertOfficialBindAvailable(String ownerId, MicrosoftIdentityChain.OfficialProfile profile, long now) {
        assertOfficialUuidAvailable(ownerId, profile, now);
        String conflict = localNameConflict(ownerId, profile);
        if (conflict != null) {
            throw new IllegalArgumentException(conflict);
        }
        // 正版角色不落在已有角色上就会成为新的游戏 ID
        if (players.findPlayerByUuid(profile.id()).isEmpty() && attachedRole(ownerId, profile) == null) gameIdSlotCheck.accept(ownerId);
    }

    /** UUID 维度的冲突裁决（他人绑定、冷却期、UUID 被离线/他人角色占用）；角色名冲突单独裁决。 */
    private void assertOfficialUuidAvailable(String ownerId, MicrosoftIdentityChain.OfficialProfile profile, long now) {
        String officialUuid = profile.id();
        Optional<OfficialBind> existing = binds.findBindByUuid(officialUuid);
        if (existing.isPresent()) {
            OfficialBind bind = existing.get();
            if (!ownerId.equals(bind.ownerId()) && OfficialBind.STATUS_ACTIVE.equals(bind.status())) {
                throw new IllegalArgumentException("该正版角色已绑定在其他站点账号名下");
            }
            if (!ownerId.equals(bind.ownerId()) && bind.unboundAt() != null
                    && now - bind.unboundAt() < REBIND_COOLDOWN) {
                throw new IllegalArgumentException("该正版角色解绑后需 72 小时冷却才能换绑");
            }
        }
        players.findPlayerByUuid(officialUuid).ifPresent(player -> {
            if (!player.ownerId().equals(ownerId) || !SkinPlayer.KIND_OFFICIAL.equals(player.profileKind())) {
                throw new IllegalArgumentException("该官方 UUID 已被现有角色占用，拒绝覆盖；请联系管理员迁移处理");
            }
        });
    }

    /** 站点角色名冲突：新官方名已被他人角色或本人离线角色占用时返回原因，否则 null。 */
    private String localNameConflict(String ownerId, MicrosoftIdentityChain.OfficialProfile profile) {
        SkinPlayer holder = players.findPlayerByName(profile.name()).orElse(null);
        if (holder == null) return null;
        if (!holder.ownerId().equals(ownerId)) return "角色名「" + profile.name() + "」已被其他玩家的角色占用，拒绝覆盖";
        if (holder.uuid().equalsIgnoreCase(profile.id()) || SkinPlayer.KIND_OFFICIAL.equals(holder.profileKind())) return null;
        SkinPlayer attached = attachedRole(ownerId, profile);
        if (attached != null && attached.uuid().equalsIgnoreCase(holder.uuid())) return null;
        return "角色名「" + profile.name() + "」是你名下的离线角色，尚未开通游戏登录或已关联其他正版，暂不能转为正版；"
                + "请先为该角色开通游戏登录（转正版后进服 UUID 和背包不变），或联系管理员";
    }

    /** 同步正版角色名与官方皮肤；皮肤导入失败不影响已验证的账号绑定。 */
    private void syncOfficialPlayer(String ownerId, MicrosoftIdentityChain.OfficialProfile profile, long now) {
        syncOfficialPlayer(ownerId, profile, now, false);
    }

    /** keepSkinWhenUnknown：仅按 UUID 查询公开档案改名时没有皮肤信息，保留现有皮肤而不是清空。 */
    private void syncOfficialPlayer(String ownerId, MicrosoftIdentityChain.OfficialProfile profile, long now,
                                    boolean keepSkinWhenUnknown) {
        // 1.7.6：正版皮肤写入 official_textures 缓存（生效与否由角色的皮肤来源决定），
        // 角色自身的 skinHash / capeHash 只保存玩家在皮肤库的选择，续签不再覆盖。
        SkinPlayer existing = players.findPlayerByUuid(profile.id()).orElse(null);
        SkinPlayer attached = existing == null ? attachedRole(ownerId, profile) : null;
        if (profile.skinUrl() != null && !profile.skinUrl().isBlank()) {
            String officialUuid = normalizeUuid(profile.id());
            var cached = players.findOfficialTextures(officialUuid).orElse(null);
            String model = "slim".equalsIgnoreCase(profile.skinModel()) ? "slim" : "default";
            String skinHash = cached != null && profile.skinUrl().equals(cached.skinUrl()) && cached.skinHash() != null
                    ? cached.skinHash()
                    : textureImporter.importOfficialSkin(profile.skinUrl(), model, ownerId, profile.name()).orElse(null);
            if (skinHash != null) {
                boolean changed = cached == null || !skinHash.equals(cached.skinHash()) || !model.equals(cached.skinModel());
                players.saveOfficialTextures(new online.yudream.base.plugin.skin.domain.valobj.OfficialTextures(
                        officialUuid, profile.name(), skinHash, model, profile.skinUrl(),
                        cached == null ? null : cached.capeHash(), cached == null ? null : cached.capeUrl(),
                        now, changed ? Long.valueOf(now) : cached.changedAt(), null));
            }
        } else if (!keepSkinWhenUnknown) {
            // 官方档案已没有自定义皮肤：缓存记为无皮肤（游戏内显示默认 Steve/Alex），不改玩家自选材质
            String officialUuid = normalizeUuid(profile.id());
            var cached = players.findOfficialTextures(officialUuid).orElse(null);
            boolean changed = cached == null || cached.skinHash() != null;
            players.saveOfficialTextures(new online.yudream.base.plugin.skin.domain.valobj.OfficialTextures(
                    officialUuid, profile.name(), null, null, null,
                    cached == null ? null : cached.capeHash(), cached == null ? null : cached.capeUrl(),
                    now, changed ? Long.valueOf(now) : cached.changedAt(), null));
        }
        if (attached != null) {
            if (!profile.name().equals(attached.name())) {
                players.savePlayer(new SkinPlayer(attached.uuid(), attached.ownerId(), profile.name(),
                        profile.name().toLowerCase(java.util.Locale.ROOT), attached.skinHash(), attached.capeHash(),
                        attached.migratedPid(), now, attached.profileKind(), attached.offlineIdentityId()));
            }
            return;
        }
        SkinPlayer official = new SkinPlayer(profile.id(), ownerId, profile.name(),
                profile.name().toLowerCase(java.util.Locale.ROOT),
                existing == null ? null : existing.skinHash(),
                existing == null ? null : existing.capeHash(),
                existing == null ? null : existing.migratedPid(), now,
                SkinPlayer.KIND_OFFICIAL, null);
        if (existing != null) players.savePlayer(official);
        else gameIdSlot.accept(ownerId, () -> players.savePlayer(official));
    }

    // ---- 正版档案传播（改名 / YGLogin premiumId / 身份桥）----

    /**
     * 官方链路验证到的档案向站点各处传播：站点角色名冲突 → 扩展只读核对 → 扩展写入 → 本插件官方角色。
     * 官方 UUID 是不变主键，只有名称会变化。返回 null 表示已传播；返回原因表示冲突（不改任何名称）。
     */
    private String syncVerifiedProfile(String ownerId, String previousName,
                                       MicrosoftIdentityChain.OfficialProfile profile, long now) {
        return syncVerifiedProfile(ownerId, previousName, profile, now, false);
    }

    private String syncVerifiedProfile(String ownerId, String previousName,
                                       MicrosoftIdentityChain.OfficialProfile profile, long now,
                                       boolean keepSkinWhenUnknown) {
        String conflict = localNameConflict(ownerId, profile);
        if (conflict != null) {
            return conflict;
        }
        PluginOfficialProfileSync.OfficialProfileChange change = new PluginOfficialProfileSync.OfficialProfileChange(
                ownerId, normalizeUuid(profile.id()), previousName, profile.name());
        List<PluginOfficialProfileSync> syncs = profileSyncs();
        for (PluginOfficialProfileSync sync : syncs) {
            Optional<String> reason;
            try {
                reason = sync.renameConflict(change);
            } catch (RuntimeException | LinkageError failure) {
                throw new IllegalStateException("暂时无法核对游戏登录档案，请稍后重试", failure);
            }
            if (reason != null && reason.filter(text -> !text.isBlank()).isPresent()) {
                return reason.get();
            }
        }
        for (PluginOfficialProfileSync sync : syncs) {
            try {
                sync.apply(change);
            } catch (RuntimeException | LinkageError failure) {
                throw new IllegalStateException("游戏登录档案同步失败，请稍后重试", failure);
            }
        }
        syncOfficialPlayer(ownerId, profile, now, keepSkinWhenUnknown);
        return null;
    }

    private static void requireNoConflict(String conflict) {
        if (conflict != null) {
            throw new IllegalArgumentException(conflict);
        }
    }

    /** 已有绑定的传播：冲突时登记冲突并保持原名，否则更新角色名快照并清除冲突标记。 */
    private OfficialBind propagateToBind(OfficialBind bind, MicrosoftIdentityChain.OfficialProfile profile,
                                         long now, boolean msRefreshStored) {
        return propagateToBind(bind, profile, now, msRefreshStored, false);
    }

    private OfficialBind propagateToBind(OfficialBind bind, MicrosoftIdentityChain.OfficialProfile profile,
                                         long now, boolean msRefreshStored, boolean keepSkinWhenUnknown) {
        String conflict = syncVerifiedProfile(bind.ownerId(), bind.officialNameLast(), profile, now,
                keepSkinWhenUnknown);
        if (conflict != null) {
            binds.saveNameConflict(bind.officialUuid(), bind.ownerId(), profile.name(), bind.officialNameLast(),
                    conflict, now);
            System.getLogger(OfficialBindService.class.getName()).log(System.Logger.Level.WARNING,
                    "Official rename conflict for {0}: {1} -> {2}", bind.officialUuid(), bind.officialNameLast(),
                    profile.name());
            return bind;
        }
        binds.clearNameConflict(bind.officialUuid());
        return binds.saveBind(bind.withName(profile.name(), bind.xuid(), msRefreshStored));
    }

    /** 定时同步用：返回是否完成传播（冲突返回 false，下一轮继续核对）。 */
    private boolean propagateRefresh(OfficialBind bind, MicrosoftIdentityChain.OfficialProfile profile,
                                     long now, boolean msRefreshStored) {
        OfficialBind saved = propagateToBind(bind, profile, now, msRefreshStored);
        return saved != bind;
    }

    /** 会话直通 / 登录路径：传播失败不阻断主流程（下一轮定时同步重试）。 */
    private void propagateQuietly(OfficialBind bind, MicrosoftIdentityChain.OfficialProfile profile,
                                  long now, boolean msRefreshStored) {
        try {
            propagateToBind(bind, profile, now, msRefreshStored);
        } catch (RuntimeException failure) {
            System.getLogger(OfficialBindService.class.getName()).log(System.Logger.Level.WARNING,
                    "Official profile propagation deferred for {0} ({1})", bind.officialUuid(),
                    failure.getClass().getSimpleName());
        }
    }

    /** 通知扩展放下该正版身份；任一扩展失败即抛出（调用方决定拒绝解绑或保留角色）。 */
    private void releaseExtensions(OfficialBind bind) {
        for (PluginOfficialProfileSync sync : profileSyncs()) {
            try {
                sync.released(bind.ownerId(), normalizeUuid(bind.officialUuid()));
            } catch (RuntimeException | LinkageError failure) {
                throw new IllegalStateException("解绑失败：游戏登录档案暂时无法更新，请稍后重试；如持续失败请联系管理员", failure);
            }
        }
    }

    /**
     * 正版身份挂在本人离线角色上（离线转正版 / 「我是正版玩家」注册）：返回该离线角色，否则 null。
     * 此时不再另建同名官方角色（角色名在皮肤库中必须唯一），改名跟随正版同步到该离线角色。
     */
    private SkinPlayer attachedRole(String ownerId, MicrosoftIdentityChain.OfficialProfile profile) {
        String officialUuid = normalizeUuid(profile.id());
        if (players.findPlayerByUuid(profile.id()).isPresent()) return null;
        List<PluginOfficialProfileSync> syncs = profileSyncs();
        for (PluginOfficialProfileSync sync : syncs) {
            Optional<String> linked;
            try {
                linked = sync.linkedRoleUuid(ownerId, officialUuid);
            } catch (RuntimeException | LinkageError failure) {
                throw new IllegalStateException("暂时无法核对游戏登录档案，请稍后重试", failure);
            }
            if (linked != null && linked.isPresent()) {
                Optional<SkinPlayer> role = players.findPlayerByUuid(linked.get())
                        .filter(player -> ownerId.equals(player.ownerId()) && !SkinPlayer.KIND_OFFICIAL.equals(player.profileKind()));
                if (role.isPresent()) return role.get();
            }
        }
        Optional<SkinPlayer> sameName = players.findPlayerByName(profile.name())
                .filter(player -> ownerId.equals(player.ownerId()) && !SkinPlayer.KIND_OFFICIAL.equals(player.profileKind())
                        && !player.uuid().equalsIgnoreCase(profile.id()));
        if (sameName.isEmpty()) return null;
        for (PluginOfficialProfileSync sync : syncs) {
            try {
                if (sync.canAttach(ownerId, officialUuid, normalizeUuid(sameName.get().uuid()))) return sameName.get();
            } catch (RuntimeException | LinkageError failure) {
                throw new IllegalStateException("暂时无法核对游戏登录档案，请稍后重试", failure);
            }
        }
        return null;
    }

    private List<PluginOfficialProfileSync> profileSyncs() {
        try {
            List<PluginOfficialProfileSync> syncs = profileSyncs.get();
            return syncs == null ? List.of() : syncs;
        } catch (RuntimeException | LinkageError failure) {
            throw new IllegalStateException("暂时无法核对游戏登录档案，请稍后重试", failure);
        }
    }

    /** 生效中绑定的站点用户（只读，不做网络 IO）。 */
    public Optional<String> activeBindOwner(String officialUuid) {
        return binds.findBindByUuid(officialUuid)
                .filter(bind -> OfficialBind.STATUS_ACTIVE.equals(bind.status()))
                .map(OfficialBind::ownerId);
    }

    /**
     * 以官方公开档案（sessionserver 按 UUID 查询，不需要玩家令牌）核对正版角色名：
     * YGLogin 改名回推与管理员手动刷新共用。不信任调用方提供的新名称。
     */
    public Map<String, Object> refreshFromPublicProfile(String officialUuid) {
        String uuid = normalizeUuid(officialUuid);
        if (!uuid.matches("[0-9a-f]{32}")) {
            throw new IllegalArgumentException("官方 UUID 无效");
        }
        // 没有微软绑定的正版角色由登录库一侧核对改名，与「正版绑定」开关无关
        if (activeBindOwner(uuid).isEmpty()) {
            for (PluginOfficialProfileSync sync : profileSyncs()) {
                Optional<Map<String, Object>> linked = sync.refreshLinked(uuid);
                if (linked != null && linked.isPresent()) {
                    return linked.get();
                }
            }
        }
        if (!Boolean.TRUE.equals(binds.settings().get("enabled"))) {
            throw new IllegalArgumentException("正版绑定未开放");
        }
        OfficialBind current = binds.findBindByUuid(uuid)
                .filter(bind -> OfficialBind.STATUS_ACTIVE.equals(bind.status()))
                .orElseThrow(() -> new IllegalArgumentException("该正版角色未绑定站点账号"));
        // 网络查询在监视器外进行，避免阻塞其他绑定操作。
        String name = publicProfileName(uuid)
                .orElseThrow(() -> new IllegalStateException("官方档案中没有该 UUID"));
        synchronized (this) {
            OfficialBind bind = binds.findBindByUuid(uuid)
                    .filter(item -> OfficialBind.STATUS_ACTIVE.equals(item.status())
                            && item.ownerId().equals(current.ownerId()))
                    .orElseThrow(() -> new IllegalArgumentException("该正版角色未绑定站点账号"));
            MicrosoftIdentityChain.OfficialProfile profile =
                    new MicrosoftIdentityChain.OfficialProfile(uuid, name, null, null);
            assertOfficialUuidAvailable(bind.ownerId(), profile, System.currentTimeMillis());
            String previous = bind.officialNameLast();
            OfficialBind saved = propagateToBind(bind, profile, System.currentTimeMillis(), bind.msRefreshStored(), true);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("officialUuid", uuid);
            body.put("name", saved.officialNameLast());
            body.put("officialName", name);
            body.put("renamed", previous != null && !previous.equals(saved.officialNameLast()));
            body.put("conflict", binds.findNameConflict(uuid).map(doc -> doc.get("reason")).orElse(null));
            return body;
        }
    }

    /** 官方角色名已按官方当前名改好：同步绑定上的名称快照，清除冲突标记。 */
    synchronized void nameFollowed(String profileUuid, String name) {
        binds.findBindByUuid(normalizeUuid(profileUuid))
                .filter(bind -> OfficialBind.STATUS_ACTIVE.equals(bind.status()) && !name.equals(bind.officialNameLast()))
                .ifPresent(bind -> {
                    binds.saveBind(bind.withName(name, bind.xuid(), bind.msRefreshStored()));
                    binds.clearNameConflict(bind.officialUuid());
                });
    }

    /** 官方公开档案查询（测试可覆写）：200 返回当前名称，204/404 表示 UUID 不存在。 */
    protected Optional<String> publicProfileName(String officialUuid) {
        try {
            MicrosoftIdentityChain.HttpExchange.Response response = new DefaultHttpExchange().send(
                    "https://sessionserver.mojang.com/session/minecraft/profile/" + officialUuid, "GET",
                    Map.of("Accept", "application/json", "User-Agent", MicrosoftIdentityChain.USER_AGENT), null);
            if (response.status() == 204 || response.status() == 404) {
                return Optional.empty();
            }
            if (response.status() != 200) {
                throw new IllegalStateException("官方档案服务返回 " + response.status());
            }
            JsonNode json = OfficialBindDocumentRepository.parse(response.body());
            String id = json.path("id").asText("");
            String name = json.path("name").asText("");
            if (!officialUuid.equalsIgnoreCase(id) || !name.matches("[A-Za-z0-9_]{1,16}")) {
                throw new IllegalStateException("官方档案响应无效");
            }
            return Optional.of(name);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("官方档案服务暂不可用，请稍后重试", e);
        }
    }

    // ---- Microsoft 登录（宿主第三方登录 provider：microsoft / oauth2）----

    /** 登录落点返回：成功时浏览器转交站点回调页（携带一次性票据），由宿主完成登录态签发。 */
    public record LoginLanding(String redirectUrl, String officialName) {
    }

    /** exchange 结果：socialUid = 官方 UUID，authenticatedUserId = 正版绑定所属站点用户。 */
    public record LoginIdentity(String officialUuid, String officialName, String ownerId) {
    }

    /** 宿主 authorize：以宿主 state 为键保存 PKCE verifier，返回 Microsoft 授权页（state 原样回传）。 */
    public String loginAuthorizeUrl(String hostState, long now) {
        if (!loginActive()) {
            throw new IllegalStateException("微软账号登录未开放");
        }
        if (hostState == null || hostState.isBlank() || hostState.length() > 256) {
            throw new IllegalStateException("登录状态无效");
        }
        String clientId = String.valueOf(binds.settings().get("clientId"));
        String verifier = randomHex(48);
        String challenge = base64Url(claimSha256(verifier.getBytes(StandardCharsets.UTF_8)));
        binds.saveState(LOGIN_STATE_PREFIX + hostState, "", verifier, now + STATE_TTL, clientId);
        return loginChain(clientId).authorizeUrl(hostState, challenge);
    }

    /**
     * Microsoft 回调落点：一次性 state 兑换 code → Xbox → XSTS → Minecraft profile → 按官方 UUID 查正版绑定。
     * 未绑定时抛出带中文指引的 {@link IllegalArgumentException}（不自动注册、不建立宿主绑定）。
     * 已绑定时顺带同步官方改名，并签发 2 分钟一次性票据交给宿主 exchange。
     */
    public LoginLanding loginCallback(String hostState, String code, long now) {
        if (!loginActive()) {
            throw new IllegalArgumentException("微软账号登录未开放，请使用其他方式登录");
        }
        if (hostState == null || hostState.isBlank() || code == null || code.isBlank()) {
            throw new IllegalArgumentException("微软登录回调缺少 code 或 state，请回到登录页重新发起");
        }
        Map<String, Object> settings = binds.settings();
        Map<String, Object> stateDoc = binds.consumeState(LOGIN_STATE_PREFIX + hostState, now)
                .orElseThrow(() -> new IllegalArgumentException("微软登录会话无效、已过期或已被使用，请回到登录页重新发起"));
        Object stateClientId = stateDoc.get("clientId");
        if (stateClientId != null && !stateClientId.equals(settings.get("clientId"))) {
            throw new IllegalArgumentException("Azure 应用已更换，请回到登录页重新发起微软登录");
        }
        MicrosoftIdentityChain chain = loginChain(String.valueOf(settings.get("clientId")));
        MicrosoftIdentityChain.TokenGrant grant;
        MicrosoftIdentityChain.OfficialSession session;
        try {
            grant = chain.exchangeCode(code, String.valueOf(stateDoc.get("codeVerifier")));
            session = chainLogin(chain, grant);
        } catch (IllegalStateException e) {
            throw new IllegalArgumentException("微软账号验证失败：" + online.yudream.base.plugin.skin.infrastructure.official.ErrorText.message(e), e);
        }
        MicrosoftIdentityChain.OfficialProfile profile = session.profile();
        String officialUuid = normalizeUuid(profile.id());
        synchronized (this) {
            OfficialBind bind = binds.findBindByUuid(officialUuid)
                    .filter(item -> OfficialBind.STATUS_ACTIVE.equals(item.status()))
                    .orElseThrow(() -> new IllegalArgumentException(unboundMessage(profile.name(), grant.accountHint())));
            // 登录即一次官方验证：顺带同步改名；网页 OAuth 绑定同时轮换续签凭据。
            boolean oauth = METHOD_MICROSOFT_OAUTH.equals(bind.verificationMethod());
            if (oauth && grant.refreshToken() != null && !grant.refreshToken().isBlank()) {
                try {
                    safeStore(SECRET_PREFIX + officialUuid + SECRET_SUFFIX,
                            grant.refreshToken().getBytes(StandardCharsets.UTF_8));
                } catch (IllegalArgumentException ignored) {
                    // 续签凭据写入失败不影响本次登录
                }
            }
            try {
                assertOfficialUuidAvailable(bind.ownerId(), profile, now);
                propagateQuietly(bind, profile, now, oauth ? true : bind.msRefreshStored());
            } catch (IllegalArgumentException ignored) {
                // UUID 归属异常由定时同步处理；本次登录身份仍以生效绑定为准
            }
            String ticket = randomHex(24);
            binds.saveLoginTicket(ticket, hostState, officialUuid, bind.ownerId(), now + LOGIN_TICKET_TTL);
            String origin = redirectOrigin.get();
            String redirect = origin + "/external-login/callback?code=" + urlEncode(ticket)
                    + "&state=" + urlEncode(hostState)
                    + "&provider=" + urlEncode(MicrosoftExternalLoginProvider.PROVIDER_CODE)
                    + "&type=" + urlEncode(MicrosoftExternalLoginProvider.TYPE);
            return new LoginLanding(redirect, profile.name());
        }
    }

    /** 宿主 exchange：消费一次性票据（必须与宿主 state 一致），并再次确认正版绑定仍生效。 */
    public synchronized LoginIdentity loginExchange(String ticket, String hostState, long now) {
        if (!loginActive()) {
            throw new IllegalStateException("微软账号登录未开放");
        }
        Map<String, Object> doc = binds.consumeLoginTicket(ticket, now)
                .orElseThrow(() -> new IllegalStateException("微软登录票据无效或已过期，请重新登录"));
        if (hostState == null || !hostState.equals(doc.get("hostState"))) {
            throw new IllegalStateException("微软登录票据与登录状态不匹配");
        }
        String officialUuid = String.valueOf(doc.get("officialUuid"));
        OfficialBind bind = binds.findBindByUuid(officialUuid)
                .filter(item -> OfficialBind.STATUS_ACTIVE.equals(item.status())
                        && item.ownerId().equals(doc.get("ownerId")))
                .orElseThrow(() -> new IllegalStateException("正版绑定已变化，请重新登录"));
        return new LoginIdentity(officialUuid, bind.officialNameLast(), bind.ownerId());
    }

    static String unboundMessage(String officialName, String accountHint) {
        String who = officialName == null || officialName.isBlank() ? "该微软账号的正版角色"
                : "正版角色「" + officialName + "」";
        String hint = accountHint == null || accountHint.isBlank() ? "" : "（本次授权的微软账号：" + accountHint + "）";
        return who + "尚未绑定瑶光天工站点账号" + hint
                + "。请先用账号密码登录官网，在「我的角色 → 正版绑定」完成绑定后，再使用微软账号登录。";
    }

    private static String urlEncode(String value) {
        return java.net.URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String normalizeUuid(String uuid) {
        return uuid == null ? "" : uuid.replace("-", "").toLowerCase(java.util.Locale.ROOT);
    }

    // ---- helpers ----

    public Map<String, Object> bindView(OfficialBind bind) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("officialUuid", bind.officialUuid());
        view.put("officialNameLast", bind.officialNameLast());
        view.put("verificationMethod", bind.verificationMethod());
        view.put("msRefreshStored", bind.msRefreshStored());
        view.put("status", bind.status());
        view.put("verifiedAt", bind.verifiedAt());
        binds.findNameConflict(bind.officialUuid()).ifPresent(conflict -> {
            Map<String, Object> flag = new LinkedHashMap<>();
            flag.put("officialName", conflict.get("officialName"));
            flag.put("reason", conflict.get("reason"));
            flag.put("detectedAt", conflict.get("detectedAt"));
            view.put("nameConflict", flag);
        });
        return view;
    }

    protected MicrosoftIdentityChain chain(String clientId) {
        String origin = redirectOrigin.get();
        if (origin == null || origin.isBlank()) {
            throw new IllegalArgumentException("站点未配置对外地址（app.web-url / app.base-url），无法构造回调");
        }
        return chainFor(clientId, origin + BIND_CALLBACK_PATH);
    }

    /** Microsoft 登录专用链路：redirect_uri 指向本插件登录落点（需在 Azure 登记）。 */
    protected MicrosoftIdentityChain loginChain(String clientId) {
        String redirect = loginRedirectUriOrNull();
        if (redirect == null) {
            throw new IllegalArgumentException("站点未配置对外地址（app.web-url / app.base-url），无法使用微软登录");
        }
        return chainFor(clientId, redirect);
    }

    private MicrosoftIdentityChain chainFor(String clientId, String redirectUri) {
        return new MicrosoftIdentityChain(clientId, redirectUri, configuredClientSecret(), new DefaultHttpExchange());
    }

    /** Azure 机密客户端凭据（可选）；读取失败按未配置降级为纯 PKCE。 */
    private String configuredClientSecret() {
        return safeStore(AZURE_SECRET_KEY)
                .map(bytes -> new String(bytes, StandardCharsets.UTF_8))
                .filter(secret -> !secret.isBlank())
                .orElse(null);
    }

    private void assertSecretStoreWritable() {
        String probe = SECRET_PREFIX + "probe:" + randomHex(8);
        try {
            secrets.put(probe, new byte[]{1});
            secrets.delete(probe);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("宿主不支持插件密钥存储，无法启用正版续签（请升级宿主）");
        }
    }

    private void safeStore(String key, byte[] value) {
        try {
            secrets.put(key, value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("宿主不支持插件密钥存储，无法启用正版续签（请升级宿主）");
        }
    }

    private Optional<byte[]> safeStore(String key) {
        try {
            return secrets.get(key);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private void safeDeleteSecret(String key) {
        try {
            secrets.delete(key);
        } catch (RuntimeException ignored) {
            // 删除失败不阻塞解绑（密钥孤儿可由管理面清理）
        }
    }

    private static String randomHex(int bytes) {
        byte[] random = new byte[bytes];
        new SecureRandom().nextBytes(random);
        return HexFormat.of().formatHex(random);
    }

    private static String base64Url(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    private static byte[] claimSha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 默认官方链路 HTTP（java.net.http；测试注入桩）。 */
    public static final class DefaultHttpExchange implements MicrosoftIdentityChain.HttpExchange {
        private final java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(5))
                .build();

        @Override
        public Response send(String url, String method, Map<String, String> headers, String body) throws Exception {
            java.net.http.HttpRequest.Builder builder = java.net.http.HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(java.time.Duration.ofSeconds(10));
            headers.forEach(builder::header);
            if ("POST".equalsIgnoreCase(method)) {
                builder.POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                        body == null ? "" : body, StandardCharsets.UTF_8));
            } else {
                builder.GET();
            }
            java.net.http.HttpResponse<String> response =
                    client.send(builder.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body());
        }
    }
}
