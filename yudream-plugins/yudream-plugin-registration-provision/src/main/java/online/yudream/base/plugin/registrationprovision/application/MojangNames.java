package online.yudream.base.plugin.registrationprovision.application;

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
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** 正版名查询（Mojang 官方接口，失败时换 playerdb）。结果按小写名缓存 10 分钟。 */
public final class MojangNames {
    /** name = Mojang 返回的准确大小写，uuid = 32 位无横线小写。 */
    public record Premium(String name, String uuid) {}

    private record Entry(long at, Optional<Premium> value) {}

    private static final long TTL = 10 * 60_000L;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    /** 查询失败（双方接口都不可用）时抛 IllegalStateException；不存在时返回 empty。 */
    public Optional<Premium> lookup(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        Entry hit = cache.get(key);
        if (hit != null && System.currentTimeMillis() - hit.at() < TTL) return hit.value();
        Optional<Premium> value;
        try {
            value = mojang(name);
        } catch (Exception first) {
            try {
                value = playerDb(name);
            } catch (Exception second) {
                throw new IllegalStateException("暂时无法查询正版状态，请稍后重试");
            }
        }
        if (cache.size() > 5000) cache.clear();
        cache.put(key, new Entry(System.currentTimeMillis(), value));
        return value;
    }

    private Optional<Premium> mojang(String name) throws Exception {
        HttpResponse<String> r = get("https://api.minecraftservices.com/minecraft/profile/lookup/name/" + enc(name));
        if (r.statusCode() == 404 || r.statusCode() == 204) return Optional.empty();
        if (r.statusCode() != 200) throw new IllegalStateException("mojang " + r.statusCode());
        JsonNode d = mapper.readTree(r.body());
        return premium(d.path("name").asText(""), d.path("id").asText(""));
    }

    private Optional<Premium> playerDb(String name) throws Exception {
        HttpResponse<String> r = get("https://playerdb.co/api/player/minecraft/" + enc(name));
        JsonNode d = mapper.readTree(r.body());
        if (d.path("success").asBoolean(false)) {
            JsonNode p = d.path("data").path("player");
            return premium(p.path("username").asText(""), p.path("raw_id").asText(p.path("id").asText("")));
        }
        String code = d.path("code").asText("") + " " + d.path("message").asText("");
        if (code.toLowerCase(Locale.ROOT).matches(".*(not.?found|invalid).*")) return Optional.empty();
        throw new IllegalStateException("playerdb " + r.statusCode());
    }

    private static Optional<Premium> premium(String exact, String id) {
        String uuid = id.replace("-", "").toLowerCase(Locale.ROOT);
        if (!exact.matches("[A-Za-z0-9_]{1,16}") || !uuid.matches("[0-9a-f]{32}")) throw new IllegalStateException("bad reply");
        return Optional.of(new Premium(exact, uuid));
    }

    private HttpResponse<String> get(String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(6))
                .header("User-Agent", "YuDream-RegistrationProvision/1.0").header("Accept", "application/json").GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
