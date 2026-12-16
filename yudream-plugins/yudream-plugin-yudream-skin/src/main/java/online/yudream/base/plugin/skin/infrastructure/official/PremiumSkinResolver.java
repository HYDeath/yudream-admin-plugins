package online.yudream.base.plugin.skin.infrastructure.official;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.skin.domain.aggregate.SkinPlayer;
import online.yudream.base.plugin.skin.domain.valobj.OfficialTextures;
import online.yudream.base.plugin.skin.domain.valobj.SkinPreference;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * 正版皮肤同步（按需 + 定时）。
 *
 * <p>数据源：{@code sessionserver.mojang.com/session/minecraft/profile/{uuid}}（公开、无需玩家令牌）。
 * <ul>
 *   <li>按需：游戏/启动器/CSL 查询档案时取缓存；缓存超过 {@link #FRESH_MS} 后台刷新（同一 UUID 单飞），
 *       从未解析过时最多同步等待 {@link #FIRST_WAIT_MS}，超时先回落、后台继续。</li>
 *   <li>变化检测：Mojang 材质地址按内容寻址，地址相同视为未变（等价 ETag），不重复下载；
 *       地址变化才下载并以 SHA-256 入库。</li>
 *   <li>定时：{@link #refreshStale} 逐个核对超过 {@link #SCHEDULED_STALE_MS} 未核对的正版角色，
 *       每次最多 limit 个、间隔 {@link #SPACING_MS}，避免触发 Mojang 限流。</li>
 *   <li>失败：保留上次成功的材质，{@link #FAILURE_RETRY_MS} 后重试。</li>
 * </ul>
 */
public class PremiumSkinResolver {

    public static final long FRESH_MS = TimeUnit.MINUTES.toMillis(30);
    public static final long FAILURE_RETRY_MS = TimeUnit.MINUTES.toMillis(5);
    public static final long FIRST_WAIT_MS = 2500;
    public static final long SCHEDULED_STALE_MS = TimeUnit.HOURS.toMillis(6);
    public static final long SPACING_MS = 400;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 官方档案中的材质地址；empty 表示该 UUID 不存在（204/404）。网络/限流错误抛异常。 */
    public interface ProfileFetcher {
        Optional<Fetched> fetch(String premiumUuid) throws Exception;
    }

    public record Fetched(String name, String skinUrl, String skinModel, String capeUrl) {
    }

    private final YuDreamSkinRepository repository;
    private final OfficialTextureImporter importer;
    private final ProfileFetcher fetcher;
    private final ExecutorService executor;
    private final LongSupplier clock;
    private final Map<String, CompletableFuture<OfficialTextures>> inflight = new ConcurrentHashMap<>();
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    public PremiumSkinResolver(YuDreamSkinRepository repository) {
        this(repository, new OfficialTextureImporter(repository), new SessionServerFetcher(),
                Executors.newFixedThreadPool(2, runnable -> {
                    Thread thread = new Thread(runnable, "yudream-skin-premium");
                    thread.setDaemon(true);
                    return thread;
                }), System::currentTimeMillis);
    }

    public PremiumSkinResolver(YuDreamSkinRepository repository, OfficialTextureImporter importer, ProfileFetcher fetcher,
                               ExecutorService executor, LongSupplier clock) {
        this.repository = repository;
        this.importer = importer;
        this.fetcher = fetcher;
        this.executor = executor;
        this.clock = clock;
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    /** 缓存是否仍新鲜（失败记录用更短的重试间隔）。 */
    public boolean fresh(OfficialTextures cached) {
        if (cached == null || cached.checkedAt() == null) {
            return false;
        }
        long age = clock.getAsLong() - cached.checkedAt();
        return age < (cached.error() == null ? FRESH_MS : FAILURE_RETRY_MS);
    }

    /** 当前可用的正版材质：新鲜直接返回；过期返回旧值并后台刷新；从未解析则限时等待首次结果。 */
    public Optional<OfficialTextures> current(String premiumUuid, String ownerId) {
        String uuid = normalize(premiumUuid);
        if (uuid == null) {
            return Optional.empty();
        }
        Optional<OfficialTextures> cached = repository.findOfficialTextures(uuid);
        if (cached.isPresent() && fresh(cached.get())) {
            return cached;
        }
        CompletableFuture<OfficialTextures> future = refreshAsync(uuid, ownerId);
        if (cached.isPresent()) {
            return cached;
        }
        try {
            return Optional.ofNullable(future.get(FIRST_WAIT_MS, TimeUnit.MILLISECONDS));
        } catch (Exception timeoutOrFailure) {
            return Optional.empty();
        }
    }

    /** 只读缓存，不触发网络（管理视图等）。 */
    public Optional<OfficialTextures> cached(String premiumUuid) {
        return repository.findOfficialTextures(normalize(premiumUuid));
    }

    /** 后台刷新，同一 UUID 同时只有一个请求在途。 */
    public CompletableFuture<OfficialTextures> refreshAsync(String premiumUuid, String ownerId) {
        String uuid = normalize(premiumUuid);
        if (uuid == null) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<OfficialTextures> created = new CompletableFuture<>();
        CompletableFuture<OfficialTextures> existing = inflight.putIfAbsent(uuid, created);
        if (existing != null) {
            return existing;
        }
        try {
            executor.execute(() -> {
                try {
                    created.complete(refreshNow(uuid, ownerId));
                } catch (Throwable failure) {
                    created.completeExceptionally(failure);
                } finally {
                    inflight.remove(uuid, created);
                }
            });
        } catch (RuntimeException rejected) {
            inflight.remove(uuid, created);
            created.completeExceptionally(rejected);
        }
        return created;
    }

    /** 立即向 sessionserver 核对一次并写入缓存（调用方线程执行）。 */
    public OfficialTextures refreshNow(String premiumUuid, String ownerId) {
        String uuid = normalize(premiumUuid);
        if (uuid == null) {
            throw new IllegalArgumentException("正版 UUID 无效");
        }
        // 同一 UUID 串行核对：按需刷新与定时 / 手动刷新并发时不重复下载
        synchronized (locks.computeIfAbsent(uuid, ignored -> new Object())) {
            return refreshLocked(uuid, ownerId);
        }
    }

    private OfficialTextures refreshLocked(String uuid, String ownerId) {
        long now = clock.getAsLong();
        OfficialTextures previous = repository.findOfficialTextures(uuid).orElse(null);
        Optional<Fetched> fetched;
        try {
            fetched = fetcher.fetch(uuid);
        } catch (Exception unavailable) {
            return repository.saveOfficialTextures(previous == null
                    ? new OfficialTextures(uuid, null, null, null, null, null, null, now, null, "unavailable")
                    : new OfficialTextures(uuid, previous.name(), previous.skinHash(), previous.skinModel(),
                    previous.skinUrl(), previous.capeHash(), previous.capeUrl(), now, previous.changedAt(), "unavailable"));
        }
        if (fetched.isEmpty()) {
            return repository.saveOfficialTextures(new OfficialTextures(uuid, previous == null ? null : previous.name(),
                    null, null, null, null, null, now, now, "not_found"));
        }
        Fetched profile = fetched.get();
        String label = profile.name() == null || profile.name().isBlank() ? uuid : profile.name();
        String model = "slim".equalsIgnoreCase(profile.skinModel()) ? "slim" : "default";
        boolean skinFailed = false;
        String skinHash = null;
        if (profile.skinUrl() != null) {
            if (previous != null && profile.skinUrl().equals(previous.skinUrl()) && previous.skinHash() != null
                    && repository.findTextureByHash(previous.skinHash()).isPresent()) {
                skinHash = previous.skinHash();
            } else {
                skinHash = importer.importOfficialTexture(profile.skinUrl(), "skin", model, ownerId, label).orElse(null);
                if (skinHash == null) {
                    skinFailed = true;
                    skinHash = previous == null ? null : previous.skinHash();
                }
            }
        }
        boolean capeFailed = false;
        String capeHash = null;
        if (profile.capeUrl() != null) {
            if (previous != null && profile.capeUrl().equals(previous.capeUrl()) && previous.capeHash() != null
                    && repository.findTextureByHash(previous.capeHash()).isPresent()) {
                capeHash = previous.capeHash();
            } else {
                capeHash = importer.importOfficialTexture(profile.capeUrl(), "cape", "default", ownerId, label).orElse(null);
                if (capeHash == null) {
                    capeFailed = true;
                    capeHash = previous == null ? null : previous.capeHash();
                }
            }
        }
        // 导入失败：保留旧地址（与旧哈希一致），下次核对仍会重新下载
        String skinUrl = skinFailed ? (previous == null ? null : previous.skinUrl()) : profile.skinUrl();
        String capeUrl = capeFailed ? (previous == null ? null : previous.capeUrl()) : profile.capeUrl();
        boolean failed = skinFailed || capeFailed;
        boolean changed = previous == null
                || !Objects.equals(skinHash, previous.skinHash())
                || !Objects.equals(capeHash, previous.capeHash())
                || !Objects.equals(model, previous.skinModel());
        return repository.saveOfficialTextures(new OfficialTextures(uuid, profile.name(), skinHash,
                profile.skinUrl() == null ? null : model, skinUrl, capeHash, capeUrl, now,
                changed ? now : previous.changedAt(), failed ? "import_failed" : null));
    }

    /**
     * 定时核对：所有登记了正版 UUID 的角色（skin_prefs.premiumUuid）与正版绑定官方角色，
     * 只处理超过 staleMs 未核对的，最多 limit 个。返回统计。
     */
    public Map<String, Object> refreshStale(int limit, long staleMs) {
        Map<String, String> targets = new LinkedHashMap<>();
        for (SkinPlayer player : repository.findOfficialPlayers()) {
            targets.putIfAbsent(normalize(player.uuid()), player.ownerId());
        }
        int page = 1;
        while (true) {
            var batch = repository.listPreferences(page, 200);
            for (SkinPreference preference : batch) {
                if (preference.premiumUuid() != null && !preference.premiumUuid().isBlank()) {
                    targets.putIfAbsent(normalize(preference.premiumUuid()), preference.ownerId());
                }
            }
            if (batch.size() < 200) {
                break;
            }
            page++;
        }
        int checked = 0;
        int changed = 0;
        int failed = 0;
        Set<String> done = new LinkedHashSet<>();
        long now = clock.getAsLong();
        for (var entry : targets.entrySet()) {
            if (checked >= limit || Thread.currentThread().isInterrupted()) {
                break;
            }
            OfficialTextures cached = repository.findOfficialTextures(entry.getKey()).orElse(null);
            if (cached != null && cached.checkedAt() != null && now - cached.checkedAt() < staleMs) {
                continue;
            }
            if (checked > 0) {
                try {
                    Thread.sleep(SPACING_MS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            checked++;
            OfficialTextures result = refreshNow(entry.getKey(), entry.getValue());
            done.add(entry.getKey());
            if (result.error() != null && !"not_found".equals(result.error())) {
                failed++;
            } else if (result.changedAt() != null && result.changedAt() >= now) {
                changed++;
            }
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("targets", targets.size());
        stats.put("checked", checked);
        stats.put("changed", changed);
        stats.put("failed", failed);
        return stats;
    }

    public static String normalize(String uuid) {
        if (uuid == null) {
            return null;
        }
        String value = uuid.replace("-", "").trim().toLowerCase(java.util.Locale.ROOT);
        return value.matches("[0-9a-f]{32}") ? value : null;
    }

    /** 解析 sessionserver 档案 JSON（包私有以便单测）。 */
    static Fetched parseProfile(String body) throws Exception {
        JsonNode root = MAPPER.readTree(body);
        String name = root.path("name").asText(null);
        for (JsonNode property : root.path("properties")) {
            if (!"textures".equals(property.path("name").asText())) {
                continue;
            }
            String decoded = new String(Base64.getDecoder().decode(property.path("value").asText("")), StandardCharsets.UTF_8);
            JsonNode textures = MAPPER.readTree(decoded).path("textures");
            JsonNode skin = textures.path("SKIN");
            JsonNode cape = textures.path("CAPE");
            String skinUrl = skin.path("url").asText(null);
            String capeUrl = cape.path("url").asText(null);
            return new Fetched(name, httpsOrNull(skinUrl), skin.path("metadata").path("model").asText(null), httpsOrNull(capeUrl));
        }
        return new Fetched(name, null, null, null);
    }

    /** Mojang 材质地址历史上为 http://，统一改为 https:// 以通过导入器白名单。 */
    private static String httpsOrNull(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        return url.startsWith("http://") ? "https://" + url.substring("http://".length()) : url;
    }

    /** 默认数据源：Mojang sessionserver 公开档案。 */
    public static final class SessionServerFetcher implements ProfileFetcher {
        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

        @Override
        public Optional<Fetched> fetch(String premiumUuid) throws Exception {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder()
                            .uri(URI.create("https://sessionserver.mojang.com/session/minecraft/profile/" + premiumUuid))
                            .timeout(Duration.ofSeconds(6))
                            .header("Accept", "application/json")
                            .header("User-Agent", "yudream-skin")
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 204 || response.statusCode() == 404) {
                return Optional.empty();
            }
            if (response.statusCode() != 200) {
                throw new IllegalStateException("sessionserver " + response.statusCode());
            }
            return Optional.of(parseProfile(response.body()));
        }
    }
}
