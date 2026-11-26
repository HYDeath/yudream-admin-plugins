package online.yudream.base.plugin.ymcl.infrastructure.pds;

import java.util.Map;
import java.util.Set;

/** 代理配置解析；publicView 不返回 CF API Key。 */
public final class YmclResourceProxyConfig {
    private final boolean enabled;
    private final String auth;
    private final String curseforgeApiKey;
    private final int maxPending;

    private YmclResourceProxyConfig(Map<String, String> env) {
        String flag = env.getOrDefault("YUDREAM_YMCL_PROXY_ENABLED", "true").trim();
        if (!Set.of("true", "false").contains(flag)) throw new IllegalArgumentException("资源代理开关必须是 true/false");
        enabled = Boolean.parseBoolean(flag);
        auth = env.getOrDefault("YUDREAM_YMCL_PROXY_AUTH", "token").trim();
        if (!Set.of("token", "public").contains(auth)) throw new IllegalArgumentException("下载鉴权必须为下载令牌或公开下载");
        curseforgeApiKey = env.getOrDefault("YUDREAM_YMCL_CURSEFORGE_API_KEY", "").trim();
        try { maxPending = Integer.parseInt(env.getOrDefault("YUDREAM_YMCL_PROXY_MAX_PENDING", "256")); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("缓存队列上限必须是整数"); }
        if (maxPending < 1 || maxPending > 4096) throw new IllegalArgumentException("缓存队列上限范围为 1..4096");
    }

    public static YmclResourceProxyConfig fromEnvironment() { return new YmclResourceProxyConfig(System.getenv()); }
    public static YmclResourceProxyConfig fromEnvironment(Map<String, String> env) { return new YmclResourceProxyConfig(env); }
    public boolean enabled() { return enabled; }
    public String auth() { return auth; }
    String curseforgeApiKey() { return curseforgeApiKey; }
    public int maxPending() { return maxPending; }
    public Map<String, Object> publicView() {
        return Map.of("enabled", enabled, "auth", auth, "maxPending", maxPending,
                "curseforgeCredentialConfigured", !curseforgeApiKey.isBlank(), "basePath", "/v1/proxy");
    }
}
