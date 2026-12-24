package online.yudream.base.plugin.registrationprovision.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 向 Mojang 核对正版当前名。改名只认官方结果：不缓存，也不用第三方接口；查不到时抛 IllegalStateException，由调用方下一轮重试。
 * 测试以子类替换 {@link #send}。
 */
public class OfficialNames {
    public record Owner(String uuid, String name) {}

    /** 官方批量接口一次最多 10 个名字。 */
    public static final int BATCH = 10;
    private static final String LOOKUP = "https://api.minecraftservices.com/minecraft/profile/lookup/";
    private static final String SESSION = "https://sessionserver.mojang.com/session/minecraft/profile/";

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    protected record Reply(int status, String body) {}

    /** 官方 UUID 的当前名；官方没有这个账号时为空。 */
    public Optional<String> nameOf(String uuid) {
        try {
            return profile(LOOKUP + uuid, uuid);
        } catch (IllegalStateException first) {
            return profile(SESSION + uuid, uuid);
        }
    }

    private Optional<String> profile(String url, String uuid) {
        Reply reply = call(url, null);
        if (reply.status() == 204 || reply.status() == 404) return Optional.empty();
        if (reply.status() != 200) throw new IllegalStateException("正版档案服务返回 " + reply.status());
        Owner owner = owner(json(reply.body()));
        if (!owner.uuid().equals(uuid)) throw new IllegalStateException("正版档案响应无效");
        return Optional.of(owner.name());
    }

    /** 这些名字现在各属于哪个正版账号（键为小写名）；没有正版账号使用的名字不在结果里。最多 {@link #BATCH} 个。 */
    public Map<String, Owner> ownersOf(Collection<String> names) {
        if (names.size() > BATCH) throw new IllegalArgumentException("一次最多核对 " + BATCH + " 个名字");
        String body;
        try {
            body = mapper.writeValueAsString(List.copyOf(names));
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new IllegalArgumentException(error);
        }
        Reply reply = call(LOOKUP + "bulk/byname", body);
        JsonNode rows = reply.status() == 200 ? json(reply.body()) : null;
        if (rows == null || !rows.isArray()) throw new IllegalStateException("正版档案服务返回 " + reply.status());
        Map<String, Owner> owners = new HashMap<>();
        for (JsonNode row : rows) {
            Owner owner = owner(row);
            owners.put(owner.name().toLowerCase(Locale.ROOT), owner);
        }
        return owners;
    }

    private static Owner owner(JsonNode row) {
        String uuid = row.path("id").asText("").replace("-", "").toLowerCase(Locale.ROOT);
        String name = row.path("name").asText("");
        if (!uuid.matches("[0-9a-f]{32}") || !name.matches("[A-Za-z0-9_]{1,16}")) throw new IllegalStateException("正版档案响应无效");
        return new Owner(uuid, name);
    }

    private JsonNode json(String body) {
        try {
            return mapper.readTree(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new IllegalStateException("正版档案响应无效");
        }
    }

    private Reply call(String url, String body) {
        try {
            return send(url, body);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("正版档案核对已中断");
        } catch (java.io.IOException error) {
            throw new IllegalStateException("暂时连不上正版档案服务", error);
        }
    }

    /** body 为 null 时用 GET，否则用 POST。 */
    protected Reply send(String url, String body) throws java.io.IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(6))
                .header("User-Agent", "YuDream-RegistrationProvision/1.0").header("Accept", "application/json");
        if (body != null) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        HttpResponse<String> reply = client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Reply(reply.statusCode(), reply.body());
    }
}
