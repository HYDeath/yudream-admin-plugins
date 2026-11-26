package online.yudream.base.plugin.ymcl.infrastructure.pds;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 配置解析与约束；来源为加密设置或旧版服务端环境，不提供含密钥的 toString。 */
public final class YmclPdsConfig {
    private static final String PREFIX = "YUDREAM_YMCL_PDS_";
    private final String domainId;
    private final boolean enabledSetting;
    private final String driveId;
    private final String apiKey;
    private final String parentFileId;
    private final String folderName;
    private final long maxObjectBytes;
    private final Set<String> sourceHosts;
    private final String publicOrigin;

    private YmclPdsConfig(Map<String, String> env) {
        String flag = value(env, "ENABLED", "true");
        if (!Set.of("true", "false").contains(flag)) throw new IllegalArgumentException("PDS 启用开关必须是 true/false");
        enabledSetting = Boolean.parseBoolean(flag);
        domainId = value(env, "DOMAIN_ID", "");
        driveId = value(env, "DRIVE_ID", "");
        apiKey = value(env, "API_KEY", "");
        publicOrigin = value(env, "PUBLIC_ORIGIN", "").replaceAll("/+$", "");
        if (!publicOrigin.isEmpty()) {
            try {
                var uri = java.net.URI.create(publicOrigin);
                if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                        || uri.getQuery() != null || uri.getFragment() != null) throw new IllegalArgumentException();
            } catch (IllegalArgumentException e) { throw new IllegalArgumentException("本站公开地址必须是公开 HTTPS 站点地址"); }
        }
        parentFileId = value(env, "PARENT_FILE_ID", "root");
        folderName = value(env, "FOLDER_NAME", "ymcl");
        if (!domainId.isEmpty() && !domainId.matches("[a-z0-9][a-z0-9-]{0,62}")) {
            throw new IllegalArgumentException("企业代码格式错误");
        }
        if (folderName.isBlank() || folderName.length() > 128 || folderName.matches(".*[/\\\\:\\r\\n].*")
                || folderName.equals(".") || folderName.equals("..")) {
            throw new IllegalArgumentException("托管目录名称必须是单个目录名");
        }
        try {
            maxObjectBytes = Long.parseLong(value(env, "MAX_OBJECT_BYTES", "1073741824"));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("单文件上限必须是字节整数");
        }
        if (maxObjectBytes < 1 || maxObjectBytes > 8L * 1024 * 1024 * 1024) {
            throw new IllegalArgumentException("单文件上限范围为 1 字节到 8GiB");
        }
        Set<String> hosts = new LinkedHashSet<>(Set.of("cdn.modrinth.com", "cdn-alt.modrinth.com", "edge.forgecdn.net",
                "media.forgecdn.net", "mediafilez.forgecdn.net", "github.com", "objects.githubusercontent.com",
                "release-assets.githubusercontent.com", "raw.githubusercontent.com", "codeload.github.com"));
        for (String host : value(env, "SOURCE_HOSTS", "").split(",")) {
            if (host.isBlank()) continue;
            host = host.trim().toLowerCase(java.util.Locale.ROOT);
            if (!host.matches("[a-z0-9][a-z0-9.-]*\\.[a-z]{2,}")) {
                throw new IllegalArgumentException("额外下载来源只接受完整域名");
            }
            hosts.add(host);
        }
        sourceHosts = Set.copyOf(hosts);
    }

    public static YmclPdsConfig fromEnvironment() { return fromEnvironment(System.getenv()); }
    public static YmclPdsConfig fromEnvironment(Map<String, String> env) { return new YmclPdsConfig(env); }
    private static String value(Map<String, String> env, String key, String fallback) {
        String value = env.get(PREFIX + key);
        return value == null || value.isBlank() ? fallback : value.trim();
    }
    public boolean enabled() { return enabledSetting && !apiKey.isBlank() && !domainId.isBlank() && !driveId.isBlank(); }
    public boolean enabledSetting() { return enabledSetting; }
    public String domainId() { return domainId; }
    public String driveId() { return driveId; }
    String apiKey() { return apiKey; }
    public String parentFileId() { return parentFileId; }
    public String folderName() { return folderName; }
    public long maxObjectBytes() { return maxObjectBytes; }
    public Set<String> sourceHosts() { return sourceHosts; }
    public String publicOrigin() { return publicOrigin; }

    public String targetId() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (domainId + "\n" + driveId + "\n" + parentFileId + "\n" + folderName)
                            .getBytes(StandardCharsets.UTF_8))).substring(0, 24);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public Map<String, Object> publicView() {
        return Map.of("enabled", enabled(), "domainId", domainId, "driveId", driveId,
                "parentFileId", parentFileId, "folderName", folderName, "targetId", targetId(),
                "maxObjectBytes", maxObjectBytes, "sourceHosts", sourceHosts,
                "credentialConfigured", !apiKey.isBlank(), "publicOrigin", publicOrigin);
    }
}
