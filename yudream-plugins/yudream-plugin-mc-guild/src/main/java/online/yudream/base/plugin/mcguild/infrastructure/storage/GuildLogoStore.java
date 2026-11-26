package online.yudream.base.plugin.mcguild.infrastructure.storage;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;

/**
 * 公会 LOGO 对象存储读写。
 *
 * <p>键名用 {@code guild-logos/{safeGuildId}.png}：以公会 id 为锚，重复上传直接覆盖，
 * 不会留下孤儿对象；id 里的非安全字符统一替换，避免路径穿越与对象存储的特殊字符问题。</p>
 */
public class GuildLogoStore {

    private static final String PREFIX = "guild-logos/";
    private static final int MAX_KEY_LENGTH = 120;

    private final PluginFileStore files;

    public GuildLogoStore(PluginFileStore files) {
        this.files = files;
    }

    /** 公会 id → 对象键；id 为空时返回空串（调用方据此拒绝）。 */
    public static String keyOf(String guildId) {
        String safe = safe(guildId);
        return safe.isEmpty() ? "" : PREFIX + safe + ".png";
    }

    public String put(String guildId, byte[] data, String contentType) {
        String key = keyOf(guildId);
        if (key.isEmpty()) {
            throw new IllegalArgumentException("公会 id 为空，无法保存 LOGO");
        }
        return files.put(key, new ByteArrayInputStream(data), data.length, contentType);
    }

    public Optional<PluginStoredFile> get(String guildId) {
        String key = keyOf(guildId);
        if (key.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(files.get(key));
        } catch (RuntimeException e) {
            // 对象不存在时不同实现可能抛异常或返回 null，两者都按「没有 LOGO」处理。
            return Optional.empty();
        }
    }

    public void delete(String guildId) {
        String key = keyOf(guildId);
        if (key.isEmpty()) {
            return;
        }
        try {
            files.delete(key);
        } catch (RuntimeException ignored) {
            // 删除失败不影响业务结果；下次上传会覆盖同一键。
        }
    }

    /** 把任意公会 id 收敛成可安全用于对象键的片段。 */
    static String safe(String guildId) {
        if (guildId == null) {
            return "";
        }
        String trimmed = guildId.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(Math.min(trimmed.length(), MAX_KEY_LENGTH));
        for (int i = 0; i < trimmed.length() && builder.length() < MAX_KEY_LENGTH; i++) {
            char ch = trimmed.charAt(i);
            boolean allowed = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_';
            builder.append(allowed ? ch : '_');
        }
        return builder.toString();
    }

    /** 内容摘要：用于 ETag / 前端缓存失效。 */
    public static String etag(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            StringBuilder builder = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                builder.append(String.format("%02x", hash[i]));
            }
            return builder.toString();
        } catch (Exception e) {
            return Integer.toHexString(java.util.Arrays.hashCode(data));
        }
    }

    static byte[] utf8(String value) {
        return value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
    }
}
