package online.yudream.base.plugin.ymcl.interfaces.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 启动器域模式「微软正版登录」查询：POST /v1/auth/official/resolve，无需网站会话。
 * <p>
 * 服务端用调用方给的 Minecraft services access_token 向 Mojang 取档案（证明调用方持有该正版账号，
 * 绝不信任客户端自报的 UUID），再按官方 UUID 查站点账号关联。只读，不写库；按 IP 限流。
 * 已关联时只回角色名、正版名与锁定标记，不回 userId / QQ 等任何站点身份信息。
 * <p>
 * 控制器签名不含外部插件类型：Mojang 查询与站点关联查询都经构造参数注入（便于单测，未装依赖插件时注册期不失败）。
 */
public class YmclOfficialResolveController {

    /** 正版档案（Mojang 返回）。uuid 为 32 位小写十六进制。 */
    public record OfficialProfile(String uuid, String name) {}

    /** 站点侧关联结果：roleName 可为 null（关联存在但没有可用角色）；locked = 退群锁号 / 游戏登录停用 / 官网账号停用。 */
    public record LinkedAccount(String roleName, boolean locked) {}

    public interface ProfileFetcher {
        OfficialProfile fetch(String accessToken) throws InvalidTokenException, NoProfileException, UpstreamException;
    }

    public interface AccountLookup {
        /** 未关联返回 empty；查询所需插件不可用时抛 {@link LookupUnavailableException}。 */
        Optional<LinkedAccount> find(String officialUuid);
    }

    public static final class InvalidTokenException extends Exception {
        public InvalidTokenException(String message) { super(message); }
    }

    public static final class NoProfileException extends Exception {
        public NoProfileException(String message) { super(message); }
    }

    public static final class UpstreamException extends Exception {
        public UpstreamException(String message) { super(message); }
        public UpstreamException(String message, Throwable cause) { super(message, cause); }
    }

    public static final class LookupUnavailableException extends RuntimeException {
        public LookupUnavailableException(String message) { super(message); }
        public LookupUnavailableException(String message, Throwable cause) { super(message, cause); }
    }

    static final int LIMIT_PER_WINDOW = 10;
    static final long WINDOW_MILLIS = 60_000L;
    private static final int MAX_TOKEN_LENGTH = 8192;
    private static final int MAX_TRACKED_ADDRESSES = 50_000;
    private static final System.Logger LOG = System.getLogger("ymcl-adapter.official-resolve");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ProfileFetcher profiles;
    private final AccountLookup accounts;
    private final LongSupplier clock;
    private final Map<String, long[]> windows = new ConcurrentHashMap<>();

    public YmclOfficialResolveController(ProfileFetcher profiles, AccountLookup accounts) {
        this(profiles, accounts, System::currentTimeMillis);
    }

    YmclOfficialResolveController(ProfileFetcher profiles, AccountLookup accounts, LongSupplier clock) {
        this.profiles = profiles;
        this.accounts = accounts;
        this.clock = clock;
    }

    @PluginHttpEndpoint(method = "POST", path = "/v1/auth/official/resolve", wrapResult = false)
    public PluginHttpResponse resolve(PluginHttpRequest request) {
        long retryAfter = admit(clientAddress(request));
        if (retryAfter > 0) {
            return PluginHttpResponse.rawJson(429, Map.of("error", "rate_limited", "retry_after", (int) retryAfter));
        }
        String token = accessToken(request);
        if (token == null) {
            return PluginHttpResponse.rawJson(400, Map.of("error", "invalid_request"));
        }
        OfficialProfile profile;
        try {
            profile = profiles.fetch(token);
        } catch (InvalidTokenException error) {
            return PluginHttpResponse.rawJson(401, Map.of("error", "invalid_token"));
        } catch (NoProfileException error) {
            return PluginHttpResponse.rawJson(404, Map.of("error", "no_profile"));
        } catch (UpstreamException error) {
            LOG.log(System.Logger.Level.WARNING, "正版档案查询失败: {0}", describe(error));
            return PluginHttpResponse.rawJson(502, Map.of("error", "upstream"));
        }
        Optional<LinkedAccount> account;
        try {
            account = accounts.find(profile.uuid());
        } catch (LookupUnavailableException error) {
            LOG.log(System.Logger.Level.WARNING, "正版关联查询不可用: {0}", describe(error));
            return PluginHttpResponse.rawJson(503, Map.of("error", "unavailable"));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("linked", account.isPresent());
        account.ifPresent(found -> {
            body.put("roleName", found.roleName());
            if (found.locked()) body.put("locked", true);
        });
        body.put("officialName", profile.name());
        return PluginHttpResponse.rawJson(200, body);
    }

    /** 0 = 放行；否则返回需要等待的秒数。每个地址固定窗口 {@value #LIMIT_PER_WINDOW} 次 / 分钟。 */
    long admit(String address) {
        long now = clock.getAsLong();
        if (windows.size() > MAX_TRACKED_ADDRESSES) {
            windows.values().removeIf(window -> now - window[0] >= WINDOW_MILLIS);
            if (windows.size() > MAX_TRACKED_ADDRESSES) windows.clear();
        }
        long[] window = windows.compute(address, (key, current) ->
                current == null || now - current[0] >= WINDOW_MILLIS ? new long[]{now, 1} : new long[]{current[0], current[1] + 1});
        if (window[1] <= LIMIT_PER_WINDOW) return 0;
        return Math.max(1, (window[0] + WINDOW_MILLIS - now + 999) / 1000);
    }

    /**
     * 限流键：X-Real-IP（nginx 以 $remote_addr 覆盖写入，客户端无法伪造）优先；
     * 否则取 X-Forwarded-For 的最后一段（最近一跳代理追加的对端地址，而不是客户端可随意填写的第一段）。
     */
    static String clientAddress(PluginHttpRequest request) {
        String real = header(request, "X-Real-IP");
        if (real != null && !real.isBlank()) return real.trim();
        String forwarded = header(request, "X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String[] hops = forwarded.split(",");
            for (int i = hops.length - 1; i >= 0; i--) {
                if (!hops[i].isBlank()) return hops[i].trim();
            }
        }
        return "unknown";
    }

    private static String header(PluginHttpRequest request, String name) {
        if (request.headers() == null) return null;
        for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
            if (name.equalsIgnoreCase(entry.getKey()) && entry.getValue() != null && !entry.getValue().isEmpty()) {
                return String.join(",", entry.getValue());
            }
        }
        return null;
    }

    private static String accessToken(PluginHttpRequest request) {
        if (request.body() == null || request.body().isBlank()) return null;
        Map<String, Object> body;
        try {
            body = JSON.readValue(request.body(), new TypeReference<Map<String, Object>>() {});
        } catch (Exception error) {
            return null;
        }
        if (body == null || !(body.get("access_token") instanceof String token)) return null;
        token = token.trim();
        if (token.isEmpty() || token.length() > MAX_TOKEN_LENGTH) return null;
        // JWT / 不透明令牌只含可见 ASCII；拒绝空白与控制字符（防止写入请求头时注入）。
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c <= 0x20 || c >= 0x7f) return null;
        }
        return token;
    }

    /** 日志用：异常类名 + 消息，消息为空时也不会只剩空串（旧后端「转正版失败:」空 message 的教训）。 */
    static String describe(Throwable error) {
        StringBuilder text = new StringBuilder();
        for (Throwable current = error; current != null && text.length() < 400; current = current.getCause()) {
            if (text.length() > 0) text.append(" <- ");
            text.append(current.getClass().getSimpleName());
            if (current.getMessage() != null && !current.getMessage().isBlank()) text.append(": ").append(current.getMessage());
            if (current.getCause() == current) break;
        }
        return text.toString();
    }
}
