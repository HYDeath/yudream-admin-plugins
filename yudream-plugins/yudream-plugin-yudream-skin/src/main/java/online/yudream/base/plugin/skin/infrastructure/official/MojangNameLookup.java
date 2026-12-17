package online.yudream.base.plugin.skin.infrastructure.official;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 同名正版查询（与 YGLogin 一致：没有登记正版 UUID 的角色，进服时按名字取同名正版账号的皮肤）。
 * 结果缓存 10 分钟；Mojang 不可用时 1 分钟后再试，期间返回 unknown。JDK 默认 IPv4 优先。
 */
public class MojangNameLookup {

    public record Result(boolean known, String uuid) {
        public static final Result UNKNOWN = new Result(false, null);
    }

    public interface Fetcher {
        /** 返回 HTTP 状态与响应体；网络错误抛异常。 */
        Map.Entry<Integer, String> get(String name) throws Exception;
    }

    static final long CACHE_MS = 10 * 60_000L;
    static final long RETRY_MS = 60_000L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private record Cached(Result result, long expiresAt) {}

    private final Fetcher fetcher;
    private final LongSupplier clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public MojangNameLookup() {
        this(httpFetcher(), System::currentTimeMillis);
    }

    public MojangNameLookup(Fetcher fetcher, LongSupplier clock) {
        this.fetcher = fetcher;
        this.clock = clock;
    }

    /** known=true 时 uuid 为同名正版 UUID（无同名正版则为 null）；known=false 表示暂时查不到。 */
    public Result lookup(String name) {
        if (name == null || !name.matches("[A-Za-z0-9_]{1,16}")) {
            return new Result(true, null);
        }
        String key = name.toLowerCase(Locale.ROOT);
        long now = clock.getAsLong();
        Cached cached = cache.get(key);
        if (cached != null && now < cached.expiresAt()) {
            return cached.result();
        }
        Result result;
        long ttl = CACHE_MS;
        try {
            Map.Entry<Integer, String> response = fetcher.get(name);
            int status = response.getKey();
            if (status == 200) {
                JsonNode json = MAPPER.readTree(response.getValue());
                result = new Result(true, PremiumSkinResolver.normalize(json.path("id").asText(null)));
            } else if (status == 204 || status == 404) {
                result = new Result(true, null);
            } else {
                result = cached != null ? cached.result() : Result.UNKNOWN;
                ttl = RETRY_MS;
            }
        } catch (Exception unavailable) {
            result = cached != null ? cached.result() : Result.UNKNOWN;
            ttl = RETRY_MS;
        }
        if (cache.size() > 4096) {
            cache.clear();
        }
        cache.put(key, new Cached(result, now + ttl));
        return result;
    }

    private static Fetcher httpFetcher() {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
        return name -> {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("https://api.mojang.com/users/profiles/minecraft/"
                            + URLEncoder.encode(name, StandardCharsets.UTF_8)))
                    .timeout(Duration.ofSeconds(5))
                    .header("Accept", "application/json")
                    .header("User-Agent", "yudream-skin")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            return Map.entry(response.statusCode(), response.body() == null ? "" : response.body());
        };
    }
}
