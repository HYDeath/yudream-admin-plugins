package online.yudream.base.plugin.mcguild.application.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.repo.GuildRepository;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;
import online.yudream.base.plugin.mcguild.domain.valobj.SyncState;
import online.yudream.base.plugin.mcguild.infrastructure.support.GuildSnapshotParser;

/**
 * 公会快照同步：把一份 PlayerGuild 导出数据落到本地的全量快照。
 *
 * <p>三个入口共用同一条落库路径（{@link #ingest}）：</p>
 * <ul>
 *   <li>后台手动同步：管理员配置拉取地址后点「立即同步」；</li>
 *   <li>定时同步：按配置的周期拉取；</li>
 *   <li>接口推送 / 文件上传：把导出 JSON 直接 POST 或上传进来。</li>
 * </ul>
 *
 * <p>同步采用全量替换语义：快照里没有的公会会被删除。**但本站维护的 LOGO 不会被覆盖**——
 * 落库前先把已有 LOGO 键并回新快照，否则每次同步都会把玩家精挑细选的图标冲掉。</p>
 */
public class GuildSyncService {

    /** 单次快照公会数上限：防御误传的超大文件。 */
    private static final int MAX_GUILDS = 5000;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    /** 拉取响应体上限 32 MB：超出视为配置错误，而不是继续读进内存。 */
    private static final long MAX_RESPONSE_BYTES = 32L * 1024 * 1024;

    private final GuildRepository repository;
    private final GuildSettingsService settingsService;
    private final GuildSnapshotParser parser;
    private final HttpClient http;

    public GuildSyncService(GuildRepository repository, GuildSettingsService settingsService,
                            GuildSnapshotParser parser, HttpClient http) {
        this.repository = repository;
        this.settingsService = settingsService;
        this.parser = parser;
        this.http = http;
    }

    /** 同步结果，直接作为后台与接口响应。 */
    public record SyncResult(int guildCount, int memberCount, int removed, String source, long syncedAt,
                             String message) {
    }

    public SyncResult ingest(String json, String source) {
        long now = System.currentTimeMillis();
        String effectiveSource = source == null || source.isBlank() ? "manual" : source.trim();
        try {
            List<Guild> parsed = parser.parse(json, MAX_GUILDS);
            List<Guild> merged = mergeExistingLogos(parsed);
            int removed = repository.replaceAllGuilds(merged);
            int members = merged.stream().mapToInt(Guild::memberCount).sum();
            SyncState state = new SyncState(now, merged.size(), members, effectiveSource, true,
                    "同步成功：" + merged.size() + " 个公会，" + members + " 名成员");
            repository.saveSyncState(state);
            return new SyncResult(merged.size(), members, removed, effectiveSource, now, state.message());
        } catch (RuntimeException e) {
            // 失败也记录到同步状态：后台页要能直接看到「上次同步为什么失败」。
            SyncState previous = repository.findSyncState().orElseGet(SyncState::empty);
            repository.saveSyncState(new SyncState(previous.lastSyncedAt(), previous.guildCount(),
                    previous.memberCount(), effectiveSource, false, "同步失败：" + message(e)));
            throw e;
        }
    }

    /** 从配置地址拉取快照。地址未配置时抛 {@link IllegalStateException}，由控制器转成明确提示。 */
    public SyncResult pullFromSource() {
        GuildSettings settings = settingsService.settings();
        String url = settings.sourceUrl();
        if (url.isBlank()) {
            throw new IllegalStateException("尚未配置数据拉取地址，请先在公会设置里填写导出地址");
        }
        String body = fetch(url);
        return ingest(body, "url");
    }

    /** 定时任务入口：内部吞掉异常并保证不抛出，避免调度被取消。 */
    public void pullQuietly() {
        try {
            pullFromSource();
        } catch (RuntimeException | LinkageError ignored) {
            // 失败原因已经写进 sync-state，下一轮继续重试
        }
    }

    private String fetch(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("数据拉取地址不合法：" + url);
        }
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException("数据源返回 HTTP " + response.statusCode());
            }
            byte[] body = response.body();
            if (body == null || body.length == 0) {
                throw new IllegalStateException("数据源返回空内容");
            }
            if (body.length > MAX_RESPONSE_BYTES) {
                throw new IllegalStateException("数据源响应超过 " + (MAX_RESPONSE_BYTES / 1024 / 1024) + " MB 上限");
            }
            return new String(body, java.nio.charset.StandardCharsets.UTF_8);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("拉取被中断");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("拉取失败：" + e.getMessage());
        }
    }

    /** 把本地已有的 LOGO 键并回新快照：同步不应抹掉本站用户上传的图。 */
    private List<Guild> mergeExistingLogos(List<Guild> parsed) {
        if (parsed.isEmpty()) {
            return parsed;
        }
        Map<String, String> existing = new HashMap<>();
        for (Guild guild : repository.findAllGuilds()) {
            if (guild.hasLogo()) {
                existing.put(guild.guildId(), guild.logoKey());
            }
        }
        if (existing.isEmpty()) {
            return parsed;
        }
        List<Guild> merged = new ArrayList<>(parsed.size());
        for (Guild guild : parsed) {
            String logoKey = existing.get(guild.guildId());
            merged.add(logoKey == null || logoKey.isBlank() ? guild : guild.withLogoKey(logoKey));
        }
        return merged;
    }

    private static String message(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    static HttpClient defaultHttpClient() {
        return HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    }
}
