package online.yudream.base.plugin.skin.application.service;

import online.yudream.base.plugin.skin.application.cmd.AssignTextureCmd;
import online.yudream.base.plugin.skin.application.cmd.ClosetItemSaveCmd;
import online.yudream.base.plugin.skin.application.cmd.CreatePlayerCmd;
import online.yudream.base.plugin.skin.application.cmd.CreateSkinUserCmd;
import online.yudream.base.plugin.skin.application.cmd.DefaultPlayerSaveCmd;
import online.yudream.base.plugin.skin.application.cmd.MigrationCmd;
import online.yudream.base.plugin.skin.application.cmd.RenameClosetItemCmd;
import online.yudream.base.plugin.skin.application.cmd.RenamePlayerCmd;
import online.yudream.base.plugin.skin.application.cmd.SkinSettingsSaveCmd;
import online.yudream.base.plugin.skin.application.cmd.TextureUploadCmd;
import online.yudream.base.plugin.skin.application.cmd.TextureUpdateCmd;
import online.yudream.base.plugin.skin.application.dto.YuDreamSkinSummaryDTO;
import online.yudream.base.plugin.skin.domain.aggregate.SkinPlayer;
import online.yudream.base.plugin.skin.domain.aggregate.SkinClosetItem;
import online.yudream.base.plugin.skin.domain.aggregate.SkinTexture;
import online.yudream.base.plugin.skin.domain.aggregate.SkinUser;
import online.yudream.base.plugin.skin.domain.enumerate.SkinTextureType;
import online.yudream.base.plugin.skin.domain.valobj.MigrationConfig;
import online.yudream.base.plugin.skin.domain.valobj.MigrationReport;
import online.yudream.base.plugin.skin.domain.valobj.MigrationStatus;
import online.yudream.base.plugin.skin.domain.valobj.SkinSiteSettings;
import online.yudream.base.plugin.skin.domain.valobj.OfficialTextures;
import online.yudream.base.plugin.skin.domain.valobj.SkinPreference;
import online.yudream.base.plugin.skin.infrastructure.official.OfficialTextureImporter;
import online.yudream.base.plugin.skin.infrastructure.official.PremiumSkinResolver;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;
import online.yudream.base.plugin.skin.infrastructure.service.YuDreamSkinMigrationService;
import online.yudream.base.plugin.skin.infrastructure.support.HashSupport;
import online.yudream.base.plugin.skin.api.PluginSkinClosetItem;
import online.yudream.base.plugin.skin.api.PluginSkinProfile;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.skin.api.PluginSkinTexture;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;
import online.yudream.base.plugin.spi.http.PluginSseStream;

import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public class YuDreamSkinAppService implements PluginSkinService {

    private static final int SCAN_PAGE_SIZE = 200;

    private final YuDreamSkinRepository repository;
    private final YuDreamSkinMigrationService migrationService;
    /** 联合命名空间前缀供给（yudream-union 可用时由 bootstrap 注入 issuerKeyId；可空）。 */
    private volatile java.util.function.Supplier<String> unionIssuerKeySupplier = () -> "";
    /** 正版绑定服务（bootstrap 在本服务之后装配，经 setter 注入）。 */
    private volatile OfficialBindService officialBindService;
    /** 角色名释放守卫（registration-provision 等经扩展点注册；可空列表）。 */
    private volatile java.util.function.Supplier<List<online.yudream.base.plugin.skin.api.PluginSkinPlayerReleaseGuard>> releaseGuards = List::of;

    /** 正版皮肤同步（bootstrap 注入；单测可不注入，此时只读缓存）。 */
    private volatile PremiumSkinResolver premiumSkins;
    /** 公共皮肤库索引（全量扫描结果，短 TTL 缓存；写操作后失效）。 */
    private volatile GalleryIndex galleryIndex;
    private static final long GALLERY_TTL_MS = 60_000;

    private volatile online.yudream.base.plugin.skin.infrastructure.mineskin.GameTextureSigner gameTextureSigner;
    private volatile java.util.function.Consumer<String> mineSkinKeyWriter;

    public void bindGameTextureSigner(online.yudream.base.plugin.skin.infrastructure.mineskin.GameTextureSigner signer,
                                      java.util.function.Consumer<String> keyWriter) {
        this.gameTextureSigner = signer;
        this.mineSkinKeyWriter = keyWriter;
    }

    /** 角色选用的皮肤库材质排进签名队列（选用 = 插队）。 */
    public void enqueueGameTexture(SkinPlayer player, boolean priority) {
        var signer = gameTextureSigner;
        if (signer == null || player == null || player.skinHash() == null) {
            return;
        }
        textureFor(player.ownerId(), player.skinHash())
                .filter(texture -> "skin".equalsIgnoreCase(texture.type()))
                .ifPresent(texture -> signer.enqueue(texture.hash(), texture.model(), priority));
    }

    /** 定时巡检：所有角色当前选用的皮肤库材质（排队尾，已转换 / 退避中的跳过）。 */
    public int enqueueAllGameTextures() {
        if (gameTextureSigner == null) {
            return 0;
        }
        int seen = 0;
        for (int page = 1; page <= 500; page++) {
            List<SkinPlayer> batch = repository.listPlayers(page, 200);
            batch.forEach(player -> enqueueGameTexture(player, false));
            seen += batch.size();
            if (batch.size() < 200) {
                break;
            }
        }
        return seen;
    }

    /**
     * 游戏端（YGLogin）取角色的进服皮肤：
     * source=library → 皮肤库所选材质，state=ready 时带 Mojang 签名的 value/signature（原版客户端可见）；
     * source=official → 跟随正版，带 premiumUuid，由游戏端按 UUID 向 Mojang 取签名材质；
     * source=none → 未选皮肤（有 premiumUuid 时仍可用正版）。
     */
    public Map<String, Object> gameTextures(String uuid) {
        Map<String, Object> view = new java.util.LinkedHashMap<>();
        String normalized = PremiumSkinResolver.normalize(uuid);
        SkinPlayer player = normalized == null ? null : repository.findPlayerByUuid(normalized).orElse(null);
        if (player == null) {
            view.put("found", false);
            view.put("source", "none");
            return view;
        }
        view.put("found", true);
        view.put("uuid", normalized);
        view.put("name", player.name());
        SkinPreference preference = repository.findPreference(player.uuid()).orElse(null);
        String premium = premiumUuidOf(player, preference);
        boolean library = preference != null && SkinPreference.SOURCE_LIBRARY.equals(preference.skinSource());
        if (premium != null) {
            view.put("premiumUuid", premium);
        }
        if (premium != null && !library) {
            view.put("source", SkinPreference.SOURCE_OFFICIAL);
            return view;
        }
        SkinTexture skin = player.skinHash() == null ? null
                : textureFor(player.ownerId(), player.skinHash()).filter(t -> "skin".equalsIgnoreCase(t.type())).orElse(null);
        if (skin == null) {
            view.put("source", "none");
            return view;
        }
        view.put("source", SkinPreference.SOURCE_LIBRARY);
        view.put("hash", skin.hash());
        view.put("model", "slim".equalsIgnoreCase(skin.model()) ? "slim" : "default");
        var signer = gameTextureSigner;
        if (signer == null) {
            view.put("state", "disabled");
            return view;
        }
        var signed = signer.signed(skin.hash(), skin.model());
        if (signed.isPresent()) {
            view.put("state", "ready");
            view.put("value", signed.get().value());
            view.put("signature", signed.get().signature());
        } else {
            view.put("state", signer.state(skin.hash(), skin.model()));
        }
        return view;
    }

    private volatile online.yudream.base.plugin.skin.infrastructure.official.MojangNameLookup premiumNames;
    private final Map<String, String> defaultSkinHashes = new java.util.concurrent.ConcurrentHashMap<>();

    public void bindPremiumNameLookup(online.yudream.base.plugin.skin.infrastructure.official.MojangNameLookup lookup) {
        this.premiumNames = lookup;
    }

    /**
     * 服务器兜底皮肤（与 YGLogin 自带 skin-pool.json 相同，按游戏 UUID 的 Java hashCode 取模选取）。
     * 若游戏端换了自己的 skin-pool.json，这里的预览会和游戏内不同。
     */
    /** 两件默认皮肤里这一件是纤细手臂。 */
    static final String SLIM_DEFAULT_SKIN = "fe926930dff02ecc94a1dd38bda8408d7218e63adf01a2a95f53a6920d8ef09";
    static final List<String> DEFAULT_GAME_SKINS = List.of(
            "https://textures.minecraft.net/texture/355a6fdeebae6fc9e0827287ad8dfc8abac55262dda0651304eedfb4155f766b",
            "https://textures.minecraft.net/texture/fe926930dff02ecc94a1dd38bda8408d7218e63adf01a2a95f53a6920d8ef09");

    public Optional<SkinPlayer> findPlayerByUuidOrName(String uuid, String name) {
        String normalized = PremiumSkinResolver.normalize(uuid);
        if (normalized != null) {
            return repository.findPlayerByUuid(normalized);
        }
        return name == null || name.isBlank() ? Optional.empty() : repository.findPlayerByName(name.trim());
    }

    /** 本人全部角色的游戏内皮肤视图（个人中心）。 */
    public List<Map<String, Object>> myGameTextureViews(String ownerId) {
        return listPlayersByOwner(requireText(ownerId, "用户不能为空")).stream().map(this::gameTextureView).toList();
    }

    /**
     * 个人中心「游戏内皮肤来源」：与 YGLogin 进服优先级一致（皮肤库 → 正版 → 同名正版 → 默认），
     * 不含签名，只给来源、转换状态和其他玩家实际看到的皮肤（preview.hash 可走 /textures/{hash}/render）。
     */
    public Map<String, Object> gameTextureView(SkinPlayer player) {
        Map<String, Object> view = new java.util.LinkedHashMap<>();
        view.put("profileId", PremiumSkinResolver.normalize(player.uuid()));
        view.put("name", player.name());
        SkinPreference preference = repository.findPreference(player.uuid()).orElse(null);
        String premium = premiumUuidOf(player, preference);
        boolean libraryChosen = premium == null
                || (preference != null && SkinPreference.SOURCE_LIBRARY.equals(preference.skinSource()));
        view.put("premium", premium != null);
        view.put("skinSource", premium == null ? null
                : (libraryChosen ? SkinPreference.SOURCE_LIBRARY : SkinPreference.SOURCE_OFFICIAL));
        SkinTexture library = !libraryChosen || player.skinHash() == null ? null
                : textureFor(player.ownerId(), player.skinHash()).filter(t -> "skin".equalsIgnoreCase(t.type())).orElse(null);
        String source = null;
        if (library != null) {
            Map<String, Object> lib = new java.util.LinkedHashMap<>();
            lib.put("hash", library.hash());
            lib.put("model", "slim".equalsIgnoreCase(library.model()) ? "slim" : "default");
            var signer = gameTextureSigner;
            String state;
            if (signer == null) {
                state = "disabled";
            } else if (signer.signed(library.hash(), library.model()).isPresent()) {
                state = "ready";
            } else {
                state = "failed".equals(signer.state(library.hash(), library.model())) ? "failed" : "converting";
            }
            lib.put("state", state);
            if ("failed".equals(state)) {
                lib.put("reason", failureText(signer.failure(library.hash(), library.model()).orElse("")));
                lib.put("retryable", true);
            }
            view.put("library", lib);
            if ("ready".equals(state)) {
                source = "library";
                view.put("preview", preview(library.hash(), library.model()));
            }
        }
        if (source == null && premium != null) {
            source = "official";
            view.put("premiumUuid", premium);
            view.put("preview", officialPreview(premium, player.ownerId()));
        }
        if (source == null) {
            var names = premiumNames;
            var found = names == null ? online.yudream.base.plugin.skin.infrastructure.official.MojangNameLookup.Result.UNKNOWN
                    : names.lookup(player.name());
            if (found.uuid() != null) {
                source = "namesake";
                view.put("namesakeUuid", found.uuid());
                view.put("preview", officialPreview(found.uuid(), null));
            } else if (!found.known()) {
                view.put("namesakeUnknown", true);
            }
        }
        if (source == null) {
            source = "default";
            view.put("preview", defaultPreview(player.uuid()));
        }
        view.put("source", source);
        view.put("sourceLabel", switch (source) {
            case "library" -> "皮肤库";
            case "official" -> "正版";
            case "namesake" -> "同名正版";
            default -> "默认";
        });
        view.put("libraryCape", player.capeHash() != null);
        return view;
    }

    /** 失败重试（本人角色、皮肤库来源且转换失败时）。 */
    public Map<String, Object> retryGameTexture(SkinPlayer player) {
        var signer = gameTextureSigner;
        if (signer == null) {
            throw new IllegalStateException("游戏端签名材质未启用");
        }
        SkinTexture library = player.skinHash() == null ? null
                : textureFor(player.ownerId(), player.skinHash()).filter(t -> "skin".equalsIgnoreCase(t.type())).orElse(null);
        if (library == null) {
            throw new IllegalArgumentException("该角色没有使用皮肤库皮肤");
        }
        signer.retry(library.hash(), library.model());
        return gameTextureView(repository.findPlayerByUuid(player.uuid()).orElse(player));
    }

    static String failureText(String error) {
        String e = error == null ? "" : error;
        if (e.startsWith("network")) return "暂时连不上皮肤转换服务（MineSkin），稍后会自动重试";
        if (e.equals("job_timeout")) return "转换超时，稍后会自动重试";
        if (e.equals("texture_missing") || e.equals("texture_unreadable")) return "皮肤文件读取失败，请重新上传";
        if (e.contains("invalid") || e.contains("image") || e.contains("HTTP 4")) return "皮肤转换服务拒绝了这张图片，请检查 PNG 尺寸与透明区域后重新上传";
        return "转换失败，稍后会自动重试";
    }

    private static Map<String, Object> preview(String hash, String model) {
        Map<String, Object> preview = new java.util.LinkedHashMap<>();
        preview.put("hash", hash);
        preview.put("model", "slim".equalsIgnoreCase(model) ? "slim" : "default");
        return preview;
    }

    private Map<String, Object> officialPreview(String premiumUuid, String ownerId) {
        PremiumSkinResolver resolver = premiumSkins;
        OfficialTextures official = resolver == null ? repository.findOfficialTextures(premiumUuid).orElse(null)
                : resolver.current(premiumUuid, ownerId).orElse(null);
        if (official == null || official.skinHash() == null) {
            return null;
        }
        return preview(official.skinHash(), official.skinModel());
    }

    private Map<String, Object> defaultPreview(String playerUuid) {
        String plain = PremiumSkinResolver.normalize(playerUuid);
        if (plain == null) {
            return null;
        }
        java.util.UUID gameId = java.util.UUID.fromString(plain.replaceFirst(
                "(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5"));
        String url = DEFAULT_GAME_SKINS.get(Math.floorMod(gameId.hashCode(), DEFAULT_GAME_SKINS.size()));
        String hash = defaultSkinHashes.computeIfAbsent(url, u -> new OfficialTextureImporter(repository)
                .importOfficialTexture(u, "skin", "default", null, "服务器默认皮肤").orElse(""));
        if (hash.isEmpty()) {
            defaultSkinHashes.remove(url);
            return null;
        }
        return preview(hash, url.endsWith(SLIM_DEFAULT_SKIN) ? "slim" : "default");
    }

    public Map<String, Object> gameTextureStatus() {
        var signer = gameTextureSigner;
        if (signer == null) {
            return Map.of("enabled", false);
        }
        Map<String, Object> view = new java.util.LinkedHashMap<>(signer.status());
        view.put("enabled", true);
        return view;
    }

    /** 设置 / 清除 MineSkin API Key（只存密钥库，不回显）。 */
    public Map<String, Object> setMineSkinKey(String key) {
        var writer = mineSkinKeyWriter;
        if (writer == null) {
            throw new IllegalStateException("游戏端签名材质未启用");
        }
        String trimmed = key == null ? "" : key.trim();
        if (trimmed.length() > 256 || !trimmed.matches("[A-Za-z0-9._\\-]*")) {
            throw new IllegalArgumentException("MineSkin API Key 格式不正确");
        }
        writer.accept(trimmed);
        return gameTextureStatus();
    }

    public void bindPremiumSkinResolver(PremiumSkinResolver resolver) {
        this.premiumSkins = resolver;
    }

    public YuDreamSkinAppService(YuDreamSkinRepository repository, YuDreamSkinMigrationService migrationService) {
        this.repository = repository;
        this.migrationService = migrationService;
    }

    /** 装配期注入联合 issuerKeyId 供给（离线 UUID 派生的联合标识输入）。 */
    public void bindUnionIssuerKeySupplier(java.util.function.Supplier<String> supplier) {
        this.unionIssuerKeySupplier = supplier;
    }

    /** 装配期注入正版绑定服务（供启动器推送式绑定走跨插件 API）。 */
    public void bindOfficialBindService(OfficialBindService officialBindService) {
        this.officialBindService = officialBindService;
        officialBindService.bindGameIdSlots(this::requireGameIdSlot, (ownerId, save) -> withGameIdSlot(ownerId, () -> {
            save.run();
            return null;
        }));
    }

    private volatile java.util.function.Supplier<List<online.yudream.base.plugin.skin.api.PluginSkinGameLogin>> gameLogins = List::of;

    /** 装配期注入皮肤库登录扩展来源（registration-provision 写 YGLogin skinId）。 */
    public void bindGameLogins(java.util.function.Supplier<List<online.yudream.base.plugin.skin.api.PluginSkinGameLogin>> supplier) {
        this.gameLogins = supplier == null ? List::of : supplier;
    }

    /** 本人角色的皮肤库登录状态；未接入游戏登录服务时返回不可用。 */
    public online.yudream.base.plugin.skin.api.PluginSkinGameLogin.State gameLoginState(String playerName, String ownerId) {
        PluginSkinProfile profile = bareProfile(ownedPlayer(playerName, ownerId));
        return gameLogin().map(extension -> extension.state(profile))
                .orElse(new online.yudream.base.plugin.skin.api.PluginSkinGameLogin.State(false, false, false, "游戏登录服务未接入"));
    }

    public online.yudream.base.plugin.skin.api.PluginSkinGameLogin.State updateGameLogin(String playerName, String ownerId, boolean enabled) {
        PluginSkinProfile profile = bareProfile(ownedPlayer(playerName, ownerId));
        var extension = gameLogin().orElseThrow(() -> new IllegalStateException("游戏登录服务未接入"));
        return extension.update(profile, enabled);
    }

    private Optional<online.yudream.base.plugin.skin.api.PluginSkinGameLogin> gameLogin() {
        try {
            List<online.yudream.base.plugin.skin.api.PluginSkinGameLogin> list = gameLogins.get();
            return list == null || list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
        } catch (RuntimeException | LinkageError failure) {
            return Optional.empty();
        }
    }

    private SkinPlayer ownedPlayer(String playerName, String ownerId) {
        SkinPlayer player = repository.findPlayerByName(playerName)
                .orElseThrow(() -> new SkinPlayerNotFoundException(playerName));
        if (ownerId == null || !ownerId.equals(player.ownerId())) {
            throw new IllegalArgumentException("只能管理自己的角色");
        }
        return player;
    }

    /** 装配期注入角色名释放守卫来源（删除/改名前逐个询问）。 */
    public void bindPlayerReleaseGuards(
            java.util.function.Supplier<List<online.yudream.base.plugin.skin.api.PluginSkinPlayerReleaseGuard>> supplier) {
        this.releaseGuards = supplier == null ? List::of : supplier;
    }

    /** 删除或改名会释放原角色名：仍有外部游戏登录引用时拒绝，避免他人认领后旧密码仍可进入游戏。 */
    private void assertReleasable(SkinPlayer player) {
        List<online.yudream.base.plugin.skin.api.PluginSkinPlayerReleaseGuard> guards;
        try {
            guards = releaseGuards.get();
        } catch (RuntimeException | LinkageError failure) {
            throw new SkinPlayerReleaseBlockedException(503, "RELEASE_GUARD_UNAVAILABLE",
                    "暂时无法核对该角色的游戏登录状态，请稍后重试");
        }
        if (guards == null || guards.isEmpty()) {
            return;
        }
        PluginSkinProfile profile = bareProfile(player);
        for (var guard : guards) {
            Optional<String> reason;
            try {
                reason = guard.releaseBlockedReason(profile);
            } catch (RuntimeException | LinkageError failure) {
                throw new SkinPlayerReleaseBlockedException(503, "RELEASE_GUARD_UNAVAILABLE",
                        "暂时无法核对该角色的游戏登录状态，请稍后重试");
            }
            if (reason != null && reason.filter(text -> !text.isBlank()).isPresent()) {
                throw new SkinPlayerReleaseBlockedException(409, "PLAYER_IN_USE", reason.get());
            }
        }
    }

    public YuDreamSkinSummaryDTO summary() {
        return new YuDreamSkinSummaryDTO(0, repository.playerCount(), repository.textureCount(),
                repository.closetCount(), repository.optionCount(), settings());
    }

    public List<SkinUser> listUsers(int page, int size) {
        return List.of();
    }

    public Optional<SkinUser> findUser(String userId) {
        return Optional.empty();
    }

    public SkinUser createUser(CreateSkinUserCmd cmd) {
        throw new IllegalArgumentException("皮肤用户由系统用户模块管理");
    }

    public List<SkinPlayer> listPlayers(int page, int size) {
        return repository.listPlayers(page, size);
    }

    public List<SkinPlayer> listPlayersByOwner(String ownerId) {
        return repository.findPlayersByOwner(requireText(ownerId, "用户不能为空"));
    }

    public List<SkinPlayer> listPlayersByOwner(String ownerId, int page, int size) {
        return repository.findPlayersByOwner(requireText(ownerId, "用户不能为空"), page, size);
    }

    public Optional<SkinPlayer> findPlayer(String name) {
        return repository.findPlayerByName(name);
    }

    public Optional<SkinPlayer> defaultPlayer(String ownerId) {
        String userId = requireText(ownerId, "用户不能为空");
        return repository.findDefaultPlayerUuid(userId)
                .flatMap(repository::findPlayerByUuid)
                .filter(player -> userId.equals(player.ownerId()));
    }

    public SkinPlayer setDefaultPlayer(String ownerId, DefaultPlayerSaveCmd cmd) {
        String userId = requireText(ownerId, "用户不能为空");
        SkinPlayer player = repository.findPlayerByName(requireText(cmd.name(), "角色名不能为空"))
                .orElseThrow(() -> new SkinPlayerNotFoundException(cmd.name()));
        if (!userId.equals(player.ownerId())) {
            throw new IllegalArgumentException("只能设置自己的角色为默认角色");
        }
        repository.saveDefaultPlayerUuid(userId, player.uuid());
        return player;
    }

    /** Minecraft 角色名规则（authlib-injector 联合断言同规则）：3-16 位英文、数字或下划线。 */
    private static final java.util.regex.Pattern PLAYER_NAME_PATTERN = java.util.regex.Pattern.compile("[A-Za-z0-9_]{3,16}");

    public SkinPlayer createPlayer(CreatePlayerCmd cmd, Long currentUserId) {
        String name = requireText(cmd.name(), "角色名不能为空");
        if (!PLAYER_NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("角色名必须为 3-16 位英文、数字或下划线，不允许中文或特殊字符");
        }
        repository.findPlayerByName(name).ifPresent(ignored -> {
            throw new IllegalArgumentException("角色名已存在");
        });
        String ownerId = hasText(cmd.ownerId())
                ? cmd.ownerId().trim()
                : currentUserId == null ? "system" : String.valueOf(currentUserId);
        return withGameIdSlot(ownerId, () -> saveNewPlayer(ownerId, name));
    }

    private final Object gameIdSlots = new Object();

    /** 新增角色前核对名额并保存，两步在同一把锁内，避免并发创建超过上限。已有的超额角色不受影响。 */
    <T> T withGameIdSlot(String ownerId, java.util.function.Supplier<T> create) {
        synchronized (gameIdSlots) {
            requireGameIdSlot(ownerId);
            return create.get();
        }
    }

    void requireGameIdSlot(String ownerId) {
        if ("system".equals(ownerId)) return; // 站点自用角色，不属于任何玩家
        int max = settings().safeMaxPlayersPerUser();
        long used = repository.findPlayersByOwner(ownerId).stream().filter(player -> !slotFreed(player)).count();
        if (used >= max) {
            throw new IllegalArgumentException("每个官网账号最多 " + max + " 个游戏 ID（主号包含在内），名额已用完");
        }
    }

    private boolean slotFreed(SkinPlayer player) {
        try {
            var guards = releaseGuards.get();
            PluginSkinProfile profile = bareProfile(player);
            return guards != null && guards.stream().anyMatch(guard -> guard.slotFreed(profile));
        } catch (RuntimeException | LinkageError failure) {
            return false; // 核对不了时按仍占用处理
        }
    }

    private SkinPlayer saveNewPlayer(String ownerId, String name) {
        // 锁内再查一次同名，避免两个请求同时通过前面的检查
        repository.findPlayerByName(name).ifPresent(ignored -> {
            throw new IllegalArgumentException("角色名已存在");
        });
        String offlineIdentityId = newOfflineIdentityId();
        SkinPlayer player = repository.savePlayer(new SkinPlayer(
                nextOfflineUuid(ownerId, offlineIdentityId),
                ownerId,
                name,
                name.toLowerCase(Locale.ROOT),
                null,
                null,
                null,
                System.currentTimeMillis(),
                SkinPlayer.KIND_OFFLINE,
                offlineIdentityId
        ));
        if (defaultPlayer(ownerId).isEmpty()) {
            repository.saveDefaultPlayerUuid(ownerId, player.uuid());
        }
        return player;
    }

    /**
     * 新角色离线 UUID（UUIDv5 确定性派生：联合 issuerKeyId ‖ 宿主用户 ‖ 不可变联合角色 ID；
     * **不含角色名**）。identityId 是每次新建随机生成的联合角色标识，删号重建绝不复用；
     * 仍检查全局 UUID 文档键，作为理论哈希碰撞的 fail-closed 保护。
     */
    private String nextOfflineUuid(String ownerId, String offlineIdentityId) {
        String candidate = HashSupport.offlineUuid(unionIssuerKeySupplier.get(), ownerId, offlineIdentityId);
        if (repository.findPlayerByUuid(candidate).isPresent()) {
            throw new IllegalArgumentException("生成的离线角色 UUID 已存在，请重试创建");
        }
        return candidate;
    }

    private String newOfflineIdentityId() {
        byte[] random = new byte[16];
        new java.security.SecureRandom().nextBytes(random);
        return java.util.HexFormat.of().formatHex(random);
    }

    /** 角色数超过上限的老账号（只报告）。 */
    public List<Map<String, Object>> overLimitOwners() {
        Map<String, List<SkinPlayer>> owners = new java.util.TreeMap<>();
        for (int page = 1; ; page++) {
            List<SkinPlayer> batch = repository.listPlayers(page, 200);
            batch.stream().filter(player -> player.ownerId() != null && !"system".equals(player.ownerId()))
                    .forEach(player -> owners.computeIfAbsent(player.ownerId(), ignored -> new java.util.ArrayList<>()).add(player));
            if (batch.size() < 200) break;
        }
        List<Map<String, Object>> result = new java.util.ArrayList<>();
        owners.forEach((owner, players) -> {
            List<String> names = players.size() <= SkinSiteSettings.MAX_GAME_IDS ? List.of()
                    : players.stream().filter(player -> !slotFreed(player)).map(SkinPlayer::name).toList();
            if (names.size() > SkinSiteSettings.MAX_GAME_IDS) result.add(Map.of("userId", owner, "count", names.size(), "roles", names));
        });
        return result;
    }

    public SkinPlayer assignTextures(String playerName, AssignTextureCmd cmd) {
        SkinPlayer player = repository.findPlayerByName(playerName)
                .orElseThrow(() -> new SkinPlayerNotFoundException(playerName));
        String skinHash = blankToNull(cmd.skinHash());
        String capeHash = blankToNull(cmd.capeHash());
        if (skinHash != null) {
            requireSkinTexture(player.ownerId(), skinHash);
        }
        if (capeHash != null) {
            requireCapeTexture(player.ownerId(), capeHash);
        }
        markLibraryIfSkinChanged(player, skinHash);
        return repository.savePlayer(player.withTextures(skinHash, capeHash));
    }

    public SkinPlayer assignOwnTextures(String playerName, String ownerId, AssignTextureCmd cmd) {
        SkinPlayer player = repository.findPlayerByName(playerName)
                .orElseThrow(() -> new SkinPlayerNotFoundException(playerName));
        String userId = requireText(ownerId, "用户不能为空");
        if (!player.ownerId().equals(userId)) {
            throw new IllegalArgumentException("只能操作自己的角色");
        }
        String skinHash = blankToNull(cmd.skinHash());
        String capeHash = blankToNull(cmd.capeHash());
        if (skinHash != null && !Objects.equals(skinHash, player.skinHash())) {
            requireOwnTexture(userId, skinHash, "skin");
        }
        if (capeHash != null && !Objects.equals(capeHash, player.capeHash())) {
            requireOwnTexture(userId, capeHash, "cape");
        }
        markLibraryIfSkinChanged(player, skinHash);
        return repository.savePlayer(player.withTextures(skinHash, capeHash));
    }

    public SkinPlayer renamePlayer(String playerName, RenamePlayerCmd cmd) {
        SkinPlayer player = repository.findPlayerByName(playerName)
                .orElseThrow(() -> new SkinPlayerNotFoundException(playerName));
        if (SkinPlayer.KIND_OFFICIAL.equals(player.profileKind())) {
            throw new IllegalArgumentException("正版角色名由 Microsoft Java 版资料维护，不能手动修改");
        }
        String newName = requireText(cmd.name(), "角色名不能为空");
        repository.findPlayerByName(newName)
                .filter(existing -> !existing.uuid().equals(player.uuid()))
                .ifPresent(ignored -> {
                    throw new IllegalArgumentException("角色名已存在");
                });
        if (!newName.equals(player.name())) {
            assertReleasable(player);
        }
        // 与新建角色、正版改名同步共用一把锁再核对一次，避免两个角色同时改成同一个名字
        synchronized (gameIdSlots) {
            if (repository.findPlayersByName(newName).stream().anyMatch(existing -> !existing.uuid().equals(player.uuid()))) {
                throw new IllegalArgumentException("角色名已存在");
            }
            SkinPlayer current = repository.findPlayerByUuid(player.uuid()).filter(latest -> latest.name().equals(player.name()))
                    .orElseThrow(() -> new IllegalStateException("角色名刚刚有变化，请刷新后重试"));
            return repository.savePlayer(current.withName(newName));
        }
    }

    public SkinPlayer renameOwnPlayer(String playerName, String ownerId, RenamePlayerCmd cmd) {
        SkinPlayer player = repository.findPlayerByName(playerName)
                .orElseThrow(() -> new SkinPlayerNotFoundException(playerName));
        if (!player.ownerId().equals(requireText(ownerId, "用户不能为空"))) {
            throw new IllegalArgumentException("只能操作自己的角色");
        }
        return renamePlayer(playerName, cmd);
    }

    public void deletePlayer(String playerName) {
        SkinPlayer player = repository.findPlayerByName(playerName)
                .orElseThrow(() -> new SkinPlayerNotFoundException(playerName));
        if (SkinPlayer.KIND_OFFICIAL.equals(player.profileKind())) {
            throw new IllegalArgumentException("请先解除正版绑定，不能直接删除正版角色");
        }
        assertReleasable(player);
        repository.findDefaultPlayerUuid(player.ownerId())
                .filter(uuid -> uuid.equalsIgnoreCase(player.uuid()))
                .ifPresent(ignored -> repository.saveDefaultPlayerUuid(player.ownerId(), null));
        repository.deletePlayer(player.uuid());
        repository.deletePreference(player.uuid());
    }

    public void deleteOwnPlayer(String playerName, String ownerId) {
        SkinPlayer player = repository.findPlayerByName(playerName)
                .orElseThrow(() -> new SkinPlayerNotFoundException(playerName));
        String userId = requireText(ownerId, "用户不能为空");
        if (!player.ownerId().equals(userId)) {
            throw new IllegalArgumentException("只能操作自己的角色");
        }
        if (SkinPlayer.KIND_OFFICIAL.equals(player.profileKind())) {
            throw new IllegalArgumentException("请先解除正版绑定，不能直接删除正版角色");
        }
        assertReleasable(player);
        repository.findDefaultPlayerUuid(userId)
                .filter(uuid -> uuid.equalsIgnoreCase(player.uuid()))
                .ifPresent(ignored -> repository.saveDefaultPlayerUuid(userId, null));
        repository.deletePlayer(player.uuid());
        repository.deletePreference(player.uuid());
    }

    /** 管理端列表：每个文件一条；任何一位上传者公开了它就显示为公开。 */
    public List<SkinTexture> listTextures(int page, int size) {
        return repository.listTextures(page, size).stream()
                .map(texture -> isPublic(texture) || !anyPublic(texture) ? texture
                        : texture.withMetadata(texture.name(), true))
                .toList();
    }

    /** 该文件对此用户可见的记录：自己的上传优先，其次是公开的上传；每个文件至多一条。 */
    public List<SkinTexture> listVisibleTextures(String userId, boolean manage, int page, int size) {
        if (manage) {
            return listTextures(page, size);
        }
        String owner = requireText(userId, "用户不能为空");
        int safePage = Math.max(page, 1);
        int safeSize = Math.max(size, 1);
        long start = (safePage - 1L) * safeSize;
        Map<String, List<SkinTexture>> extras = repository.listExtraUploads().stream()
                .collect(java.util.stream.Collectors.groupingBy(SkinTexture::hash));
        List<SkinTexture> result = new java.util.ArrayList<>();
        long visibleIndex = 0;
        int sourcePage = 1;
        while (true) {
            List<SkinTexture> batch = repository.listTextures(sourcePage, SCAN_PAGE_SIZE);
            for (SkinTexture primary : batch) {
                SkinTexture texture = pick(primary, extras.getOrDefault(primary.hash(), List.of()), owner).orElse(null);
                if (texture == null || visibleIndex++ < start) {
                    continue;
                }
                result.add(texture);
                if (result.size() >= safeSize) {
                    return result;
                }
            }
            if (batch.size() < SCAN_PAGE_SIZE) {
                return result;
            }
            sourcePage++;
        }
    }

    // ---- 同一文件的多份上传记录 ----

    /** 上传、改公开、删除、收进衣柜互斥：避免同一文件的并发操作互相覆盖，或刚被收藏的文件被删掉。 */
    private final Object textureLock = new Object();

    private static boolean isPublic(SkinTexture texture) {
        return Boolean.TRUE.equals(texture.publicAccess());
    }

    private boolean anyPublic(SkinTexture primary) {
        return isPublic(primary) || repository.findExtraUploads(primary.hash()).stream().anyMatch(YuDreamSkinAppService::isPublic);
    }

    /** 用户自己的上传记录。 */
    private Optional<SkinTexture> ownUpload(String userId, String hash) {
        if (!hasText(userId) || !hasText(hash)) {
            return Optional.empty();
        }
        Optional<SkinTexture> primary = repository.findTextureByHash(hash);
        return primary.isEmpty() || userId.equals(primary.get().uploaderId()) ? primary
                : repository.findExtraUpload(userId, hash);
    }

    /** 自己的记录 → 最早的公开记录（主记录优先）。 */
    private static Optional<SkinTexture> pick(SkinTexture primary, List<SkinTexture> extras, String userId) {
        if (userId != null && userId.equals(primary.uploaderId())) {
            return Optional.of(primary);
        }
        Optional<SkinTexture> own = extras.stream().filter(texture -> texture.uploaderId().equals(userId)).findFirst();
        if (own.isPresent()) {
            return own;
        }
        return isPublic(primary) ? Optional.of(primary)
                : extras.stream().filter(YuDreamSkinAppService::isPublic).min(BY_UPLOAD_TIME);
    }

    private static final java.util.Comparator<SkinTexture> BY_UPLOAD_TIME = java.util.Comparator.comparing(
            (SkinTexture texture) -> texture.uploadedAt() == null ? 0L : texture.uploadedAt());

    /**
     * 某位玩家眼中的材质：自己上传的用自己的名称、类型和手臂；从皮肤库收藏的沿用收藏时的类型和手臂；
     * 都没有时用主记录。别人上传、修改同一文件不会改变这里的结果。
     */
    private Optional<SkinTexture> textureFor(String userId, String hash) {
        if (!hasText(hash)) {
            return Optional.empty();
        }
        Optional<SkinTexture> primary = repository.findTextureByHash(hash);
        if (primary.isEmpty() || !hasText(userId) || userId.equals(primary.get().uploaderId())) {
            return primary;
        }
        Optional<SkinTexture> own = repository.findExtraUpload(userId, hash);
        if (own.isPresent()) {
            return own;
        }
        return primary.map(texture -> repository.findClosetByUserAndTexture(userId, hash)
                .filter(item -> hasText(item.type()))
                .map(item -> texture.withAppearance(item.type(), item.model()))
                .orElse(texture));
    }

    /** 主记录的类型 / 手臂要变时，先给没有记下外观的旧收藏补上当前值。 */
    private void pinCollected(SkinTexture before, String userId, String type, String model) {
        if (Objects.equals(before.type(), type) && Objects.equals(before.model(), model)) {
            return;
        }
        repository.findClosetByTexture(before.hash()).stream()
                .filter(item -> !hasText(item.type()) && !item.userId().equals(userId))
                .forEach(item -> repository.saveClosetItem(item.withAppearance(before.type(), before.model())));
    }

    public SkinTexture uploadTexture(TextureUploadCmd cmd, Long currentUserId) {
        String uploaderId = currentUserId == null ? "system" : String.valueOf(currentUserId);
        SkinTexture texture = saveUploadedTexture(cmd, uploaderId);
        galleryIndex = null;
        return texture;
    }

    public SkinTexture uploadOwnTexture(TextureUploadCmd cmd, String ownerId, Long currentUserId) {
        String userId = requireText(ownerId, "用户不能为空");
        SkinTexture texture = saveUploadedTexture(cmd, userId);
        repository.saveClosetItem(userId, texture.hash(), texture.name(), texture.type(), texture.model());
        galleryIndex = null;
        return texture;
    }

    public void deleteTexture(String hash) {
        synchronized (textureLock) {
            removeTexture(hash);
        }
    }

    private void removeTexture(String hash) {
        SkinTexture texture = requireTexture(requireText(hash, "材质不能为空"));
        repository.findClosetByTexture(texture.hash()).forEach(item -> repository.deleteClosetItem(item.id()));
        allPlayers().stream()
                .filter(player -> texture.hash().equals(player.skinHash()) || texture.hash().equals(player.capeHash()))
                .forEach(player -> repository.savePlayer(player.withTextures(
                        texture.hash().equals(player.skinHash()) ? null : player.skinHash(),
                        texture.hash().equals(player.capeHash()) ? null : player.capeHash()
                )));
        repository.findExtraUploads(texture.hash()).forEach(item -> repository.deleteExtraUpload(item.uploaderId(), item.hash()));
        repository.deleteTexture(texture);
        galleryIndex = null;
    }

    public SkinTexture updateOwnTexture(String hash, String ownerId, TextureUpdateCmd cmd) {
        requireTexture(requireText(hash, "材质不能为空"));
        String userId = requireText(ownerId, "用户不能为空");
        String name = requireText(cmd.name(), "材质名称不能为空");
        if (name.length() > 40) {
            throw new IllegalArgumentException("材质名称最多 40 个字符");
        }
        boolean publicAccess = settings().publicUploadEnabled() && Boolean.TRUE.equals(cmd.publicAccess());
        synchronized (textureLock) {
            SkinTexture own = ownUpload(userId, hash.trim())
                    .orElseThrow(() -> new IllegalArgumentException("只能修改自己上传的材质"));
            SkinTexture saved = saveUpload(own.withMetadata(name, publicAccess));
            galleryIndex = null;
            return saved;
        }
    }

    /**
     * 管理端修改：名称只改主记录。设为私有时对所有上传者生效；设为公开时，只有原本没有人公开才会公开主记录，
     * 避免管理员只改名字却把某位玩家的私有上传公开了。
     */
    public SkinTexture updateTexture(String hash, TextureUpdateCmd cmd) {
        String name = requireText(cmd.name(), "材质名称不能为空");
        boolean publicAccess = Boolean.TRUE.equals(cmd.publicAccess());
        synchronized (textureLock) {
            SkinTexture texture = requireTexture(requireText(hash, "材质不能为空"));
            List<SkinTexture> extras = repository.findExtraUploads(texture.hash());
            boolean othersPublic = extras.stream().anyMatch(YuDreamSkinAppService::isPublic);
            if (!publicAccess) {
                extras.stream().filter(YuDreamSkinAppService::isPublic)
                        .forEach(item -> repository.saveExtraUpload(item.withMetadata(item.name(), false)));
            }
            SkinTexture saved = repository.saveTexture(texture.withMetadata(name,
                    publicAccess && (isPublic(texture) || !othersPublic)));
            galleryIndex = null;
            return publicAccess ? saved.withMetadata(name, true) : saved;
        }
    }

    private SkinTexture saveUpload(SkinTexture upload) {
        boolean primary = repository.findTextureByHash(upload.hash())
                .filter(texture -> upload.uploaderId().equals(texture.uploaderId())).isPresent();
        return primary ? repository.saveTexture(upload) : repository.saveExtraUpload(upload);
    }

    /**
     * 删除自己上传的材质，只动自己的记录、衣柜和角色。
     * 还有别人上传过同一文件时，文件与对方的记录都保留；只是有人在穿 / 收藏时，文件保留并改为下架（取消公开），
     * 避免他人角色突然变回默认皮肤。
     */
    public Map<String, Object> deleteOwnTexture(String hash, String ownerId) {
        requireTexture(requireText(hash, "材质不能为空"));
        String userId = requireText(ownerId, "用户不能为空");
        synchronized (textureLock) {
            SkinTexture own = ownUpload(userId, hash.trim())
                    .orElseThrow(() -> new IllegalArgumentException("只能删除自己上传的材质"));
            galleryIndex = null;
            SkinTexture primary = requireTexture(own.hash());
            Map<String, Object> result = new java.util.LinkedHashMap<>();
            if (!userId.equals(primary.uploaderId())) {
                detachOwn(userId, own.hash());
                repository.deleteExtraUpload(userId, own.hash());
                result.put("deleted", true);
                result.put("unpublished", false);
                return result;
            }
            repository.deleteExtraUpload(userId, own.hash());
            SkinTexture heir = repository.findExtraUploads(own.hash()).stream().min(BY_UPLOAD_TIME).orElse(null);
            if (heir != null) {
                // 主记录移交给下一位上传者，他的名称、类型、手臂和公开设置保持不变
                pinCollected(primary, heir.uploaderId(), heir.type(), heir.model());
                detachOwn(userId, own.hash());
                repository.saveTexture(heir.withObjectKey(primary.objectKey()));
                repository.deleteExtraUpload(heir.uploaderId(), heir.hash());
                result.put("deleted", true);
                result.put("unpublished", false);
                return result;
            }
            long othersUsing = allPlayers().stream()
                    .filter(player -> !userId.equals(player.ownerId()))
                    .filter(player -> own.hash().equals(player.skinHash()) || own.hash().equals(player.capeHash()))
                    .count();
            long othersCollected = repository.findClosetByTexture(own.hash()).stream()
                    .filter(item -> !userId.equals(item.userId()))
                    .count();
            if (othersUsing == 0 && othersCollected == 0) {
                if (repository.usedByOfficialTextures(own.hash()) || defaultSkinHashes.containsValue(own.hash())) {
                    // 正版皮肤同步或服务器默认皮肤也在用这个文件：只去掉上传者，文件留下
                    detachOwn(userId, own.hash());
                    repository.saveTexture(new SkinTexture(primary.hash(), OfficialTextureImporter.OFFICIAL_SKIN_PREFIX + "同步",
                            primary.type(), primary.model(), primary.contentType(), primary.size(), null, false,
                            primary.objectKey(), null, primary.uploadedAt()));
                } else {
                    deleteTexture(own.hash());
                }
                result.put("deleted", true);
                result.put("unpublished", false);
                return result;
            }
            repository.saveTexture(primary.withMetadata(primary.name(), false));
            detachOwn(userId, own.hash());
            result.put("deleted", false);
            result.put("unpublished", true);
            result.put("inUse", othersUsing + othersCollected);
            return result;
        }
    }

    /** 从本人衣柜与本人角色上移除。 */
    private void detachOwn(String userId, String hash) {
        repository.findClosetByUserAndTexture(userId, hash).ifPresent(item -> repository.deleteClosetItem(item.id()));
        repository.findPlayersByOwner(userId).stream()
                .filter(player -> hash.equals(player.skinHash()) || hash.equals(player.capeHash()))
                .forEach(player -> repository.savePlayer(player.withTextures(
                        hash.equals(player.skinHash()) ? null : player.skinHash(),
                        hash.equals(player.capeHash()) ? null : player.capeHash())));
    }

    private SkinTexture saveUploadedTexture(TextureUploadCmd cmd, String uploaderId) {
        SkinTextureType type = SkinTextureType.from(hasText(cmd.type()) ? cmd.type() : cmd.model());
        // 所有上传入口统一校验：≤200KB、PNG 文件头、可解码、皮肤 / 披风尺寸
        byte[] bytes = TextureImages.validate(cmd.base64(), "cape".equalsIgnoreCase(type.yggdrasilType()));
        String userId = requireText(uploaderId, "用户不能为空");
        String hash = HashSupport.sha256(bytes);
        String contentType = "image/png";
        boolean publicAccess = settings().publicUploadEnabled() && (cmd.publicAccess() == null || cmd.publicAccess());
        synchronized (textureLock) {
            SkinTexture primary = repository.findTextureByHash(hash).orElse(null);
            // 内容寻址：文件已在就不重写，也不动别人的记录
            boolean stored = primary != null && fileReadable(primary);
            String objectKey = stored ? primary.objectKey() : repository.saveTextureFile(hash, bytes, contentType);
            SkinTexture upload = new SkinTexture(
                    hash,
                    hasText(cmd.name()) ? cmd.name().trim() : hash,
                    type.yggdrasilType(),
                    type.model(),
                    contentType,
                    (long) bytes.length,
                    userId,
                    publicAccess,
                    objectKey,
                    null,
                    System.currentTimeMillis()
            );
            if (primary == null) {
                return repository.saveTexture(upload);
            }
            if (userId.equals(primary.uploaderId())) {
                pinCollected(primary, userId, upload.type(), upload.model());
                return repository.saveTexture(upload);
            }
            if (!stored) {
                repository.saveTexture(primary.withObjectKey(objectKey));
            }
            return repository.saveExtraUpload(upload);
        }
    }

    private boolean fileReadable(SkinTexture texture) {
        try {
            var file = repository.readTextureFile(texture).orElse(null);
            if (file == null || file.inputStream() == null) {
                return false;
            }
            try (var input = file.inputStream()) {
                return input.read() >= 0;
            }
        } catch (Exception missing) {
            return false;
        }
    }

    public List<SkinClosetItem> listCloset(String userId, int page, int size) {
        return hasText(userId) ? repository.findClosetByUser(userId.trim(), page, size) : repository.listClosetItems(page, size);
    }

    /** 衣柜列表视图（带派生 textureType）：/me/closet 等用户侧端点使用。 */
    public List<PluginSkinClosetItem> listClosetItemViews(String userId, int page, int size) {
        return listCloset(userId, page, size).stream().map(this::toClosetItemView).toList();
    }

    public SkinClosetItem saveClosetItem(ClosetItemSaveCmd cmd, Long currentUserId) {
        String userId = hasText(cmd.userId()) ? cmd.userId().trim() : currentUserId == null ? "system" : String.valueOf(currentUserId);
        String textureHash = requireText(cmd.textureHash(), "材质不能为空");
        synchronized (textureLock) {
            SkinTexture texture = visibleUpload(userId, textureHash).orElseGet(() -> requireTexture(textureHash));
            return repository.saveClosetItem(userId, texture.hash(), hasText(cmd.itemName()) ? cmd.itemName().trim() : texture.name(),
                    texture.type(), texture.model());
        }
    }

    public SkinClosetItem saveOwnClosetItem(ClosetItemSaveCmd cmd, String ownerId, Long currentUserId) {
        String userId = requireText(ownerId, "用户不能为空");
        String textureHash = requireText(cmd.textureHash(), "材质不能为空");
        requireTexture(textureHash);
        synchronized (textureLock) {
            SkinTexture texture = visibleUpload(userId, textureHash)
                    .orElseThrow(() -> new IllegalArgumentException("只能收藏公开材质或自己上传的私有材质"));
            return saveClosetItem(new ClosetItemSaveCmd(userId, texture.hash(), cmd.itemName()), currentUserId);
        }
    }

    /** 自己的上传或公开的上传；都不是时为空。 */
    private Optional<SkinTexture> visibleUpload(String userId, String hash) {
        return repository.findTextureByHash(hash)
                .flatMap(primary -> pick(primary, repository.findExtraUploads(hash), userId));
    }

    public SkinClosetItem renameClosetItem(String id, RenameClosetItemCmd cmd) {
        SkinClosetItem item = repository.findClosetItem(requireText(id, "衣柜项不能为空"))
                .orElseThrow(() -> new IllegalArgumentException("衣柜项不存在"));
        return repository.saveClosetItem(item.withItemName(requireText(cmd.itemName(), "显示名称不能为空")));
    }

    public SkinClosetItem renameOwnClosetItem(String id, String userId, RenameClosetItemCmd cmd) {
        SkinClosetItem item = repository.findClosetItem(requireText(id, "衣柜项不能为空"))
                .orElseThrow(() -> new IllegalArgumentException("衣柜项不存在"));
        if (!item.userId().equals(requireText(userId, "用户不能为空"))) {
            throw new IllegalArgumentException("只能操作自己的衣柜");
        }
        return repository.saveClosetItem(item.withItemName(requireText(cmd.itemName(), "显示名称不能为空")));
    }

    public void deleteClosetItem(String id) {
        repository.deleteClosetItem(requireText(id, "衣柜项不能为空"));
    }

    public void deleteOwnClosetItem(String id, String userId) {
        SkinClosetItem item = repository.findClosetItem(requireText(id, "衣柜项不能为空"))
                .orElseThrow(() -> new IllegalArgumentException("衣柜项不存在"));
        if (!item.userId().equals(requireText(userId, "用户不能为空"))) {
            throw new IllegalArgumentException("只能操作自己的衣柜");
        }
        repository.deleteClosetItem(item.id());
    }

    public SkinSiteSettings settings() {
        return repository.settings();
    }

    public SkinSiteSettings saveSettings(SkinSettingsSaveCmd cmd) {
        int maxPlayers = cmd.maxPlayersPerUser() == null ? SkinSiteSettings.defaults().maxPlayersPerUser() : cmd.maxPlayersPerUser();
        if (maxPlayers < 0) {
            throw new IllegalArgumentException("最多角色数不能小于 0");
        }
        return repository.saveSettings(new SkinSiteSettings(new SkinSiteSettings(maxPlayers, null, null).safeMaxPlayersPerUser(), cmd.allowPublicUpload(), cmd.siteNotice()));
    }

    public MigrationReport migrate(MigrationCmd cmd) {
        return migrationService.migrate(new MigrationConfig(
                cmd.host(),
                cmd.port(),
                cmd.database(),
                cmd.username(),
                cmd.password(),
                cmd.textureBaseDir(),
                cmd.textureArchiveBase64(),
                cmd.textureArchiveName()
        ));
    }

    public MigrationStatus startMigration(MigrationCmd cmd) {
        return migrationService.start(new MigrationConfig(
                cmd.host(),
                cmd.port(),
                cmd.database(),
                cmd.username(),
                cmd.password(),
                cmd.textureBaseDir(),
                cmd.textureArchiveBase64(),
                cmd.textureArchiveName()
        ));
    }

    public MigrationStatus migrationStatus() {
        return migrationService.status();
    }

    public PluginSseStream migrationEvents() {
        return migrationService.events();
    }

    @Override
    public List<PluginSkinProfile> findProfilesByOwner(String ownerId) {
        if (!hasText(ownerId)) {
            return List.of();
        }
        return repository.findPlayersByOwner(ownerId.trim()).stream().map(this::toProfile).toList();
    }

    @Override
    public Optional<PluginSkinProfile> findProfileByName(String name) {
        return repository.findPlayerByName(name).map(this::toProfile);
    }

    @Override
    public Optional<PluginSkinProfile> findProfileByUuid(String uuid) {
        return repository.findPlayerByUuid(uuid).map(this::toProfile);
    }

    @Override
    public List<PluginSkinProfile> findProfilesByNames(List<String> names) {
        if (names == null) {
            return List.of();
        }
        return names.stream()
                .map(this::findProfileByName)
                .flatMap(Optional::stream)
                .toList();
    }

    @Override
    public List<PluginSkinClosetItem> findClosetByOwner(String ownerId) {
        if (!hasText(ownerId)) {
            return List.of();
        }
        return repository.findAllClosetByUser(ownerId.trim()).stream()
                .map(this::toClosetItemView)
                .toList();
    }

    @Override
    public PluginSkinClosetItem uploadClosetSkin(String ownerId, String name, String model, String base64) {
        return uploadClosetSkin(ownerId, name, model, base64, false);
    }

    @Override
    public PluginSkinClosetItem uploadClosetCape(String ownerId, String name, String base64) {
        return uploadClosetCape(ownerId, name, base64, false);
    }

    @Override
    public PluginSkinClosetItem uploadClosetSkin(String ownerId, String name, String model, String base64, boolean publicAccess) {
        // type 置空让 SkinTextureType.from 按 model（slim/classic）解析
        return uploadToCloset(ownerId, new TextureUploadCmd(name, null, model, "image/png", base64, publicAccess));
    }

    @Override
    public PluginSkinClosetItem uploadClosetCape(String ownerId, String name, String base64, boolean publicAccess) {
        return uploadToCloset(ownerId, new TextureUploadCmd(name, "cape", "default", "image/png", base64, publicAccess));
    }

    private PluginSkinClosetItem uploadToCloset(String ownerId, TextureUploadCmd cmd) {
        String userId = requireText(ownerId, "用户不能为空");
        SkinTexture texture = uploadOwnTexture(cmd, userId, null);
        return new PluginSkinClosetItem(userId + ":" + texture.hash(), texture.hash(), texture.name(), System.currentTimeMillis(), texture.type());
    }

    @Override
    public Optional<PluginSkinTexture> findTextureFor(String ownerId, String hash) {
        return textureFor(ownerId, hash)
                .map(texture -> isPublic(texture) || texture.uploaderId() != null && texture.uploaderId().equals(ownerId)
                        ? texture : texture.withMetadata(texture.name(), anyPublic(texture)))
                .map(this::toTexture);
    }

    @Override
    public Map<String, Object> updateMyUpload(String ownerId, String hash, String name, boolean publicAccess) {
        updateOwnTexture(hash, ownerId, new TextureUpdateCmd(name, publicAccess));
        return myUploads(ownerId).stream().filter(row -> hash.trim().equals(row.get("hash"))).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("只能修改自己上传的材质"));
    }

    @Override
    public Map<String, Object> deleteMyUpload(String ownerId, String hash) {
        return deleteOwnTexture(hash, ownerId);
    }

    @Override
    public PluginSkinProfile createPlayerForOwner(String ownerId, String name) {
        String userId = requireText(ownerId, "用户不能为空");
        SkinPlayer player = createPlayer(new CreatePlayerCmd(requireText(name, "角色名不能为空"), userId), null);
        return toProfile(player);
    }

    @Override
    public java.util.Map<String, Object> bindOfficialFromLauncher(String ownerId, String accessToken, Long expiresAt) {
        OfficialBindService service = officialBindService;
        if (service == null) {
            throw new IllegalArgumentException("正版绑定服务未就绪，请重启站点或联系管理员");
        }
        return service.bindOfficialFromLauncher(requireText(ownerId, "用户不能为空"), accessToken, expiresAt);
    }

    @Override
    public boolean isOfficialProfile(String profileUuid) {
        OfficialBindService service = officialBindService;
        if (service == null || !hasText(profileUuid)) {
            return false;
        }
        return repository.findPlayerByUuid(profileUuid)
                .filter(player -> SkinPlayer.KIND_OFFICIAL.equals(player.profileKind()))
                .filter(player -> service.activeBindOwner(player.uuid()).filter(player.ownerId()::equals).isPresent())
                .isPresent();
    }

    @Override
    public Optional<String> officialBindOwner(String officialUuid) {
        OfficialBindService service = officialBindService;
        String uuid = PremiumSkinResolver.normalize(officialUuid);
        return service == null || uuid == null ? Optional.empty() : service.activeBindOwner(uuid);
    }

    @Override
    public java.util.Map<String, Object> refreshOfficialProfile(String officialUuid) {
        OfficialBindService service = officialBindService;
        if (service == null) {
            throw new IllegalStateException("正版绑定服务未就绪");
        }
        return service.refreshFromPublicProfile(requireText(officialUuid, "官方 UUID 不能为空"));
    }

    @Override
    public java.util.Set<String> followOfficialNames(Map<String, String> names) {
        Map<String, String> moving = new java.util.LinkedHashMap<>();
        java.util.Set<String> blocked = new java.util.LinkedHashSet<>();
        // 与新建角色共用一把锁，核对完到保存之间不会有人占走新名
        synchronized (gameIdSlots) {
            names.forEach((uuid, name) -> {
                if (name == null || !name.matches("[A-Za-z0-9_]{1,16}")) {
                    throw new IllegalArgumentException("正版角色名无效");
                }
                repository.findPlayerByUuid(uuid).filter(player -> !name.equals(player.name()))
                        .ifPresent(player -> moving.put(plainUuid(player.uuid()), name));
            });
            if (moving.values().stream().map(name -> name.toLowerCase(java.util.Locale.ROOT)).distinct().count() < moving.size()) {
                throw new IllegalArgumentException("同一批里有重复的正版角色名");
            }
            // 占用者也在本批改成别的名字，才算让出；它自己改不成时占用仍然成立，所以核对到不再变化为止
            boolean settled;
            do {
                settled = true;
                for (var entry : List.copyOf(moving.entrySet())) {
                    boolean free = repository.findPlayersByName(entry.getValue()).stream()
                            .map(holder -> plainUuid(holder.uuid()))
                            .allMatch(holder -> holder.equals(entry.getKey())
                                    || moving.containsKey(holder) && !moving.get(holder).equalsIgnoreCase(entry.getValue()));
                    if (!free) {
                        moving.remove(entry.getKey());
                        blocked.add(entry.getKey());
                        settled = false;
                    }
                }
            } while (!settled);
            moving.forEach((uuid, name) -> repository.findPlayerByUuid(uuid)
                    .ifPresent(player -> repository.savePlayer(player.withName(name))));
        }
        // 绑定快照放在锁外更新：正版绑定流程先拿自己的锁再拿上面那把，反过来会互相等待
        OfficialBindService binds = officialBindService;
        if (binds != null) {
            moving.forEach(binds::nameFollowed);
        }
        return blocked;
    }

    @Override
    public void removeClosetSkin(String ownerId, String itemId) {
        deleteOwnClosetItem(itemId, requireText(ownerId, "用户不能为空"));
    }

    public static final int CLOSET_NAME_MAX = 32;

    @Override
    public PluginSkinClosetItem renameClosetItem(String ownerId, String itemId, String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("名称不能为空");
        }
        if (trimmed.codePointCount(0, trimmed.length()) > CLOSET_NAME_MAX) {
            throw new IllegalArgumentException("名称最多 " + CLOSET_NAME_MAX + " 个字");
        }
        SkinClosetItem saved = renameOwnClosetItem(itemId, requireText(ownerId, "用户不能为空"),
                new RenameClosetItemCmd(trimmed));
        return toClosetItemView(saved);
    }

    @Override
    public List<PluginSkinTexture> findVisibleTextures(String ownerId, int page, int size) {
        return listVisibleTextures(requireText(ownerId, "用户不能为空"), false, page, size)
                .stream()
                .map(this::toTexture)
                .toList();
    }

    @Override
    public PluginSkinClosetItem collectTextureToCloset(String ownerId, String textureHash, String itemName) {
        String userId = requireText(ownerId, "用户不能为空");
        SkinClosetItem item = saveOwnClosetItem(
                new ClosetItemSaveCmd(userId, requireText(textureHash, "材质不能为空"), itemName), userId, null);
        return toClosetItemView(item);
    }

    /** 衣柜条目视图：textureType 按材质库实时派生（旧条目无类型字段也能正确区分披风/皮肤）。 */
    private PluginSkinClosetItem toClosetItemView(SkinClosetItem item) {
        // 收藏时已记下类型；只有旧条目才需要查材质库
        String textureType = hasText(item.type()) ? item.type() : textureFor(item.userId(), item.textureHash())
                .map(SkinTexture::type)
                .filter(type -> type != null && !type.isBlank())
                .orElse("skin");
        return new PluginSkinClosetItem(item.id(), item.textureHash(), item.itemName(), item.createdAt(), textureType);
    }

    @Override
    public Optional<PluginSkinTexture> findGameSkin(String playerName) {
        if (!hasText(playerName)) {
            return Optional.empty();
        }
        return repository.findPlayerByName(playerName.trim()).map(player -> {
            Object preview = gameTextureView(player).get("preview");
            // 正版但没换过皮肤的账号没有材质，游戏里显示的也是默认皮肤
            Map<?, ?> shown = preview instanceof Map<?, ?> found ? found : defaultPreview(player.uuid());
            return shown == null ? null : texture(String.valueOf(shown.get("hash")), String.valueOf(shown.get("model")));
        });
    }

    @Override
    public Optional<PluginSkinTexture> findTextureByHash(String hash) {
        return repository.findTextureByHash(hash).map(this::toTexture);
    }

    @Override
    public Optional<PluginStoredFile> readTexture(String hash) {
        return repository.findTextureByHash(hash).flatMap(repository::readTextureFile);
    }

    @Override
    public void setProfileTexture(String uuid, String textureType, String textureHash) {
        SkinPlayer player = repository.findPlayerByUuid(uuid)
                .orElseThrow(() -> new SkinPlayerNotFoundException(uuid));
        boolean cape = "cape".equalsIgnoreCase(textureType);
        // authlib / Yggdrasil 绑定：材质类型必须与槽位一致（披风不能当皮肤，反之亦然）
        SkinTexture texture = cape ? requireCapeTexture(player.ownerId(), textureHash)
                : requireSkinTexture(player.ownerId(), textureHash);
        if (cape) {
            repository.savePlayer(player.withTextures(player.skinHash(), texture.hash()));
            return;
        }
        markLibraryIfSkinChanged(player, texture.hash());
        repository.savePlayer(player.withTextures(texture.hash(), player.capeHash()));
    }

    @Override
    public void clearProfileTexture(String uuid, String textureType) {
        SkinPlayer player = repository.findPlayerByUuid(uuid)
                .orElseThrow(() -> new SkinPlayerNotFoundException(uuid));
        if ("cape".equalsIgnoreCase(textureType)) {
            repository.savePlayer(player.withTextures(player.skinHash(), null));
            return;
        }
        markLibraryIfSkinChanged(player, null);
        repository.savePlayer(player.withTextures(null, player.capeHash()));
    }

    /**
     * 对外档案（CSL / Yggdrasil / 启动器 / 其他插件）：返回该角色<b>实际生效</b>的材质。
     * 有正版 UUID 且皮肤来源为 official（正版角色默认）→ 正版皮肤（按需从 sessionserver 同步），
     * 正版无披风时回落到皮肤库所选披风；来源为 library → 皮肤库所选材质；其余角色 → 皮肤库所选材质。
     */
    public PluginSkinProfile toProfile(SkinPlayer player) {
        Appearance appearance = appearance(player, true);
        return new PluginSkinProfile(player.uuid(), player.name(), player.ownerId(), appearance.skin(), appearance.cape(),
                appearance.lastModified());
    }

    /** 只含身份字段的档案（释放守卫 / 游戏登录开关等内部调用，不触发网络）。 */
    private PluginSkinProfile bareProfile(SkinPlayer player) {
        return new PluginSkinProfile(player.uuid(), player.name(), player.ownerId(), null, null, player.lastModified());
    }

    /** 生效外观。resolve=false 时只读缓存，不访问 Mojang。 */
    private Appearance appearance(SkinPlayer player, boolean resolve) {
        PluginSkinTexture librarySkin = textureFor(player.ownerId(), player.skinHash()).map(this::toTexture).orElse(null);
        PluginSkinTexture libraryCape = textureFor(player.ownerId(), player.capeHash()).map(this::toTexture).orElse(null);
        SkinPreference preference = repository.findPreference(player.uuid()).orElse(null);
        String premium = premiumUuidOf(player, preference);
        if (premium == null) {
            return new Appearance(null, null, librarySkin, libraryCape, null, player.lastModified());
        }
        String source = preference != null && SkinPreference.SOURCE_LIBRARY.equals(preference.skinSource())
                ? SkinPreference.SOURCE_LIBRARY : SkinPreference.SOURCE_OFFICIAL;
        PremiumSkinResolver resolver = premiumSkins;
        OfficialTextures official;
        if (SkinPreference.SOURCE_LIBRARY.equals(source) || !resolve || resolver == null) {
            official = repository.findOfficialTextures(premium).orElse(null);
        } else {
            official = resolver.current(premium, player.ownerId()).orElse(null);
        }
        if (SkinPreference.SOURCE_LIBRARY.equals(source)) {
            return new Appearance(premium, source, librarySkin, libraryCape, official, player.lastModified());
        }
        if (official == null || (official.skinHash() == null && official.error() != null)) {
            // 尚未取得正版材质（首次解析超时 / sessionserver 不可用）：回落到已有材质，后台稍后重试
            return new Appearance(premium, source, librarySkin, libraryCape, official, player.lastModified());
        }
        PluginSkinTexture skin = texture(official.skinHash(), official.skinModel());
        PluginSkinTexture cape = official.capeHash() != null ? texture(official.capeHash(), null) : libraryCape;
        long modified = Math.max(player.lastModified() == null ? 0 : player.lastModified(),
                official.changedAt() == null ? 0 : official.changedAt());
        return new Appearance(premium, source, skin, cape, official, modified == 0 ? null : modified);
    }

    private record Appearance(String premiumUuid, String skinSource, PluginSkinTexture skin, PluginSkinTexture cape,
                              OfficialTextures official, Long lastModified) {
    }

    private PluginSkinTexture texture(String hash, String modelOverride) {
        if (hash == null) {
            return null;
        }
        return repository.findTextureByHash(hash).map(this::toTexture)
                .map(texture -> modelOverride == null ? texture : new PluginSkinTexture(texture.hash(), texture.name(),
                        texture.type(), modelOverride, texture.contentType(), texture.size(), texture.objectKey(),
                        texture.publicAccess()))
                .orElse(null);
    }

    /** 正版 UUID：正版绑定官方角色即自身 UUID；否则取审核登记 / 管理员关联的 premiumUuid。 */
    private String premiumUuidOf(SkinPlayer player, SkinPreference preference) {
        if (SkinPlayer.KIND_OFFICIAL.equals(player.profileKind())) {
            return PremiumSkinResolver.normalize(player.uuid());
        }
        return preference == null ? null : PremiumSkinResolver.normalize(preference.premiumUuid());
    }

    /** 正版角色手动换皮肤：切到 library 来源（「使用正版皮肤」可切回）。 */
    private void markLibraryIfSkinChanged(SkinPlayer player, String newSkinHash) {
        if (!Objects.equals(newSkinHash, player.skinHash())) {
            useLibrarySource(player);
        }
    }

    private void useLibrarySource(SkinPlayer player) {
        SkinPreference preference = repository.findPreference(player.uuid()).orElse(null);
        if (premiumUuidOf(player, preference) == null
                || (preference != null && SkinPreference.SOURCE_LIBRARY.equals(preference.skinSource()))) {
            return;
        }
        SkinPreference base = preference != null ? preference
                : new SkinPreference(player.uuid(), player.ownerId(), null, null, null);
        repository.savePreference(base.withSource(SkinPreference.SOURCE_LIBRARY));
    }

    /** 本人角色切换皮肤来源：official（跟随正版）| library（皮肤库所选）。 */
    public Map<String, Object> setSkinSource(String playerName, String ownerId, String source) {
        SkinPlayer player = ownedPlayer(playerName, requireText(ownerId, "用户不能为空"));
        String normalized = source == null ? "" : source.trim().toLowerCase(Locale.ROOT);
        if (!SkinPreference.SOURCE_OFFICIAL.equals(normalized) && !SkinPreference.SOURCE_LIBRARY.equals(normalized)) {
            throw new IllegalArgumentException("皮肤来源只能是 official 或 library");
        }
        SkinPreference preference = repository.findPreference(player.uuid()).orElse(null);
        String premium = premiumUuidOf(player, preference);
        if (premium == null) {
            throw new IllegalStateException("该角色没有登记正版 UUID，无法使用正版皮肤");
        }
        SkinPreference base = preference != null ? preference
                : new SkinPreference(player.uuid(), player.ownerId(), null, null, null);
        repository.savePreference(base.withSource(normalized));
        PremiumSkinResolver resolver = premiumSkins;
        if (SkinPreference.SOURCE_OFFICIAL.equals(normalized) && resolver != null) {
            resolver.refreshAsync(premium, player.ownerId());
        }
        return playerView(repository.findPlayerByUuid(player.uuid()).orElse(player), true);
    }

    /** 立即向 Mojang 核对正版皮肤（玩家刚在官方换了皮肤时用；调用方负责限流）。 */
    public Map<String, Object> refreshOfficialSkin(String playerName, String ownerId) {
        SkinPlayer player = ownedPlayer(playerName, requireText(ownerId, "用户不能为空"));
        String premium = premiumUuidOf(player, repository.findPreference(player.uuid()).orElse(null));
        if (premium == null) {
            throw new IllegalStateException("该角色没有登记正版 UUID");
        }
        PremiumSkinResolver resolver = premiumSkins;
        if (resolver == null) {
            throw new IllegalStateException("正版皮肤同步未启用");
        }
        try {
            resolver.refreshAsync(premium, player.ownerId()).get(20, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception timeout) {
            throw new IllegalStateException("正版档案服务暂时无法访问，请稍后再试");
        }
        return playerView(player, false);
    }

    /**
     * 登记 / 解除角色的正版 UUID（审核登记正版账号、管理员手动关联）。premiumUuid 为空 = 解除。
     * 同一正版 UUID 只能关联一个角色；正版绑定官方角色本身就是正版 UUID，不需要也不允许再登记。
     */
    @Override
    public void linkPremiumUuid(String profileUuid, String premiumUuid) {
        SkinPlayer player = repository.findPlayerByUuid(requireText(profileUuid, "角色 UUID 不能为空"))
                .orElseThrow(() -> new SkinPlayerNotFoundException(profileUuid));
        if (SkinPlayer.KIND_OFFICIAL.equals(player.profileKind())) {
            throw new IllegalArgumentException("正版绑定角色的 UUID 即正版 UUID，无需登记");
        }
        SkinPreference preference = repository.findPreference(player.uuid()).orElse(null);
        if (!hasText(premiumUuid)) {
            if (preference != null) {
                repository.savePreference(preference.withPremiumUuid(null));
            }
            return;
        }
        String premium = PremiumSkinResolver.normalize(premiumUuid);
        if (premium == null) {
            throw new IllegalArgumentException("正版 UUID 格式无效");
        }
        repository.findPreferenceByPremiumUuid(premium)
                .filter(other -> !plainUuid(other.playerUuid()).equals(plainUuid(player.uuid())))
                .ifPresent(other -> {
                    throw new IllegalArgumentException("该正版 UUID 已关联到其他角色");
                });
        repository.findPlayerByUuid(premium)
                .filter(other -> !other.uuid().equalsIgnoreCase(player.uuid()))
                .ifPresent(other -> {
                    throw new IllegalArgumentException("该正版 UUID 已是站内另一个角色");
                });
        SkinPreference base = preference != null ? preference
                : new SkinPreference(player.uuid(), player.ownerId(), null, null, null);
        repository.savePreference(base.withPremiumUuid(premium));
        PremiumSkinResolver resolver = premiumSkins;
        if (resolver != null) {
            resolver.refreshAsync(premium, player.ownerId());
        }
    }

    private static String plainUuid(String uuid) {
        return uuid == null ? "" : uuid.replace("-", "").trim().toLowerCase(Locale.ROOT);
    }

    @Override
    public Optional<String> premiumUuid(String profileUuid) {
        if (!hasText(profileUuid)) {
            return Optional.empty();
        }
        return repository.findPlayerByUuid(profileUuid)
                .map(player -> premiumUuidOf(player, repository.findPreference(player.uuid()).orElse(null)));
    }

    /** 角色视图（/me/players 等）：在原字段上附加正版 / 生效材质信息。 */
    public Map<String, Object> playerView(SkinPlayer player, boolean resolve) {
        Appearance appearance = appearance(player, resolve);
        Map<String, Object> view = new java.util.LinkedHashMap<>();
        view.put("uuid", player.uuid());
        view.put("ownerId", player.ownerId());
        view.put("name", player.name());
        view.put("skinHash", player.skinHash());
        view.put("capeHash", player.capeHash());
        view.put("profileKind", player.profileKind());
        view.put("lastModified", player.lastModified());
        view.put("premium", appearance.premiumUuid() != null);
        view.put("premiumUuid", appearance.premiumUuid());
        view.put("skinSource", appearance.skinSource());
        view.put("effectiveSkinHash", appearance.skin() == null ? null : appearance.skin().hash());
        view.put("effectiveSkinModel", appearance.skin() == null ? null : appearance.skin().model());
        view.put("effectiveCapeHash", appearance.cape() == null ? null : appearance.cape().hash());
        OfficialTextures official = appearance.official();
        if (official != null) {
            Map<String, Object> officialView = new java.util.LinkedHashMap<>();
            officialView.put("name", official.name());
            officialView.put("skinHash", official.skinHash());
            officialView.put("skinModel", official.skinModel());
            officialView.put("capeHash", official.capeHash());
            officialView.put("checkedAt", official.checkedAt());
            officialView.put("changedAt", official.changedAt());
            officialView.put("error", official.error());
            view.put("official", officialView);
        } else {
            view.put("official", null);
        }
        return view;
    }

    public List<Map<String, Object>> myPlayerViews(String ownerId, int page, int size) {
        return listPlayersByOwner(ownerId, page, size).stream().map(player -> playerView(player, true)).toList();
    }

    // ---- 公共皮肤库 ----

    private record GalleryIndex(long builtAt, List<SkinTexture> textures, Map<String, Integer> uses,
                                Map<String, String> uploaderNames) {
    }

    private GalleryIndex galleryIndex() {
        GalleryIndex index = galleryIndex;
        if (index != null && System.currentTimeMillis() - index.builtAt() < GALLERY_TTL_MS) {
            return index;
        }
        List<SkinTexture> textures = new java.util.ArrayList<>();
        int page = 1;
        while (true) {
            List<SkinTexture> batch = repository.listTextures(page, SCAN_PAGE_SIZE);
            textures.addAll(batch);
            if (batch.size() < SCAN_PAGE_SIZE) {
                break;
            }
            page++;
        }
        // 回滚到旧版再升级后，同一人可能既是主记录又有附加记录：以主记录为准
        Map<String, String> owners = new java.util.HashMap<>();
        textures.forEach(texture -> owners.put(texture.hash(), texture.uploaderId() == null ? "" : texture.uploaderId()));
        repository.listExtraUploads().stream()
                .filter(texture -> owners.containsKey(texture.hash()) && !texture.uploaderId().equals(owners.get(texture.hash())))
                .forEach(textures::add);
        Map<String, Integer> uses = new java.util.HashMap<>();
        for (SkinPlayer player : allPlayers()) {
            if (player.skinHash() != null) {
                uses.merge(player.skinHash(), 1, Integer::sum);
            }
            if (player.capeHash() != null) {
                uses.merge(player.capeHash(), 1, Integer::sum);
            }
        }
        Map<String, String> names = new java.util.HashMap<>();
        for (SkinTexture texture : textures) {
            String uploader = texture.uploaderId();
            if (uploader != null && Boolean.TRUE.equals(texture.publicAccess()) && !names.containsKey(uploader)) {
                names.put(uploader, uploaderName(uploader));
            }
        }
        index = new GalleryIndex(System.currentTimeMillis(), List.copyOf(textures), Map.copyOf(uses),
                java.util.Collections.unmodifiableMap(names));
        galleryIndex = index;
        return index;
    }

    /** 上传者展示名：默认角色名（站内游戏身份），没有角色时不展示，避免暴露官网账号。 */
    private String uploaderName(String uploaderId) {
        try {
            return defaultPlayer(uploaderId).map(SkinPlayer::name)
                    .or(() -> repository.findPlayersByOwner(uploaderId).stream().findFirst().map(SkinPlayer::name))
                    .orElse("");
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static boolean galleryVisible(SkinTexture texture) {
        return Boolean.TRUE.equals(texture.publicAccess()) && !OfficialTextureImporter.isOfficialImport(texture);
    }

    /**
     * 公共皮肤库：其他玩家公开上传的材质（不含正版导入）。q 按名称 / 上传者角色名模糊匹配；
     * type = skin | cape | all；sort = new（最新）| hot（使用人数）。page 从 1 起，size ≤ 48。
     */
    @Override
    public Map<String, Object> gallery(String viewerId, String q, String type, String sort, int page, int size) {
        GalleryIndex index = galleryIndex();
        String keyword = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        String kind = type == null ? "all" : type.trim().toLowerCase(Locale.ROOT);
        java.util.stream.Stream<SkinTexture> stream = index.textures().stream()
                .filter(YuDreamSkinAppService::galleryVisible)
                .filter(texture -> "all".equals(kind) || kind.isBlank() || kind.equalsIgnoreCase(texture.type()))
                .filter(texture -> keyword.isEmpty()
                        || (texture.name() != null && texture.name().toLowerCase(Locale.ROOT).contains(keyword))
                        || index.uploaderNames().getOrDefault(texture.uploaderId(), "").toLowerCase(Locale.ROOT).contains(keyword));
        java.util.Comparator<SkinTexture> newest = java.util.Comparator.comparing(
                (SkinTexture texture) -> texture.uploadedAt() == null ? 0L : texture.uploadedAt()).reversed();
        java.util.Comparator<SkinTexture> order = "hot".equalsIgnoreCase(sort)
                ? java.util.Comparator.comparing((SkinTexture texture) -> index.uses().getOrDefault(texture.hash(), 0)).reversed()
                .thenComparing(newest)
                : newest;
        // 同一文件有多人公开时只列一条：自己的优先，否则最早公开上传的那位
        Map<String, SkinTexture> byHash = new java.util.LinkedHashMap<>();
        stream.sorted(BY_UPLOAD_TIME).forEach(texture -> byHash.merge(texture.hash(), texture,
                (kept, next) -> viewerId != null && viewerId.equals(next.uploaderId()) ? next : kept));
        List<SkinTexture> all = byHash.values().stream().sorted(order).toList();
        int safeSize = Math.min(Math.max(size, 1), 48);
        int safePage = Math.max(page, 1);
        int from = Math.min((safePage - 1) * safeSize, all.size());
        int to = Math.min(from + safeSize, all.size());
        List<Map<String, Object>> records = all.subList(from, to).stream().map(texture -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("hash", texture.hash());
            row.put("name", texture.name());
            row.put("type", texture.type());
            row.put("model", texture.model());
            row.put("uploadedAt", texture.uploadedAt());
            row.put("uploader", index.uploaderNames().getOrDefault(texture.uploaderId(), ""));
            row.put("uses", index.uses().getOrDefault(texture.hash(), 0));
            row.put("mine", viewerId != null && viewerId.equals(texture.uploaderId()));
            return row;
        }).toList();
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("records", records);
        body.put("total", all.size());
        body.put("page", safePage);
        body.put("size", safeSize);
        return body;
    }

    /**
     * 把公共皮肤库材质（或自己上传的材质）用到自己的角色：收进衣柜（已收藏则沿用）并按类型替换皮肤 / 披风；
     * 正版角色换皮肤后皮肤来源切为 library。
     */
    public Map<String, Object> applyTexture(String playerName, String ownerId, String hash) {
        String userId = requireText(ownerId, "用户不能为空");
        SkinPlayer player = ownedPlayer(playerName, userId);
        requireTexture(requireText(hash, "材质不能为空"));
        synchronized (textureLock) {
            SkinTexture texture = visibleUpload(userId, hash.trim())
                    .filter(item -> userId.equals(item.uploaderId()) || galleryVisible(item))
                    .orElseThrow(() -> new IllegalArgumentException("该材质未公开"));
            if (repository.findClosetByUserAndTexture(userId, texture.hash()).isEmpty()) {
                repository.saveClosetItem(userId, texture.hash(), texture.name(), texture.type(), texture.model());
            }
            return wear(player, textureFor(userId, texture.hash()).orElse(texture));
        }
    }

    private Map<String, Object> wear(SkinPlayer player, SkinTexture texture) {
        SkinPlayer saved;
        if ("cape".equalsIgnoreCase(texture.type())) {
            saved = repository.savePlayer(player.withTextures(player.skinHash(), texture.hash()));
        } else {
            useLibrarySource(player);
            saved = repository.savePlayer(player.withTextures(texture.hash(), player.capeHash()));
        }
        galleryIndex = null;
        return playerView(saved, false);
    }

    /** 我上传的材质（不含正版导入），附带使用人数，最新在前。 */
    @Override
    public List<Map<String, Object>> myUploads(String ownerId) {
        String userId = requireText(ownerId, "用户不能为空");
        GalleryIndex index = galleryIndex();
        return index.textures().stream()
                .filter(texture -> userId.equals(texture.uploaderId()))
                .filter(texture -> !OfficialTextureImporter.isOfficialImport(texture))
                .sorted(java.util.Comparator.comparing(
                        (SkinTexture texture) -> texture.uploadedAt() == null ? 0L : texture.uploadedAt()).reversed())
                .map(texture -> {
                    Map<String, Object> row = new java.util.LinkedHashMap<>();
                    row.put("hash", texture.hash());
                    row.put("name", texture.name());
                    row.put("type", texture.type());
                    row.put("model", texture.model());
                    row.put("publicAccess", Boolean.TRUE.equals(texture.publicAccess()));
                    row.put("uploadedAt", texture.uploadedAt());
                    row.put("size", texture.size());
                    row.put("uses", index.uses().getOrDefault(texture.hash(), 0));
                    return row;
                }).toList();
    }

    @Override
    public boolean publicUploadEnabled() {
        return settings().publicUploadEnabled();
    }

    private PluginSkinTexture toTexture(SkinTexture texture) {
        return new PluginSkinTexture(texture.hash(), texture.name(), texture.type(), texture.model(), texture.contentType(),
                texture.size(), texture.objectKey(), texture.publicAccess());
    }


    private SkinTexture requireTexture(String hash) {
        return repository.findTextureByHash(hash)
                .orElseThrow(() -> new IllegalArgumentException("材质不存在：" + hash));
    }

    private SkinTexture requireSkinTexture(String userId, String hash) {
        SkinTexture texture = textureFor(userId, hash).orElseGet(() -> requireTexture(hash));
        if (!"skin".equalsIgnoreCase(texture.type())) {
            throw new IllegalArgumentException("请选择皮肤材质");
        }
        return texture;
    }

    private SkinTexture requireCapeTexture(String userId, String hash) {
        SkinTexture texture = textureFor(userId, hash).orElseGet(() -> requireTexture(hash));
        if (!"cape".equalsIgnoreCase(texture.type())) {
            throw new IllegalArgumentException("请选择披风材质");
        }
        return texture;
    }

    private SkinTexture requireOwnTexture(String userId, String hash, String expectedType) {
        SkinTexture texture = "cape".equals(expectedType) ? requireCapeTexture(userId, hash) : requireSkinTexture(userId, hash);
        repository.findClosetByUserAndTexture(userId, hash)
                .orElseThrow(() -> new IllegalArgumentException("材质不在你的衣柜中"));
        return texture;
    }

    private List<SkinPlayer> allPlayers() {
        List<SkinPlayer> result = new java.util.ArrayList<>();
        int page = 1;
        while (true) {
            List<SkinPlayer> batch = repository.listPlayers(page, SCAN_PAGE_SIZE);
            result.addAll(batch);
            if (batch.size() < SCAN_PAGE_SIZE) {
                return result;
            }
            page++;
        }
    }

    private String requireText(String value, String message) {
        if (!hasText(value)) {
            throw new IllegalArgumentException(message);
        }
        return value.trim();
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private boolean isPng(byte[] bytes) {
        byte[] signature = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        if (bytes.length < signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if (bytes[i] != signature[i]) {
                return false;
            }
        }
        return true;
    }

    private String blankToNull(String value) {
        return hasText(value) ? value.trim() : null;
    }
}
