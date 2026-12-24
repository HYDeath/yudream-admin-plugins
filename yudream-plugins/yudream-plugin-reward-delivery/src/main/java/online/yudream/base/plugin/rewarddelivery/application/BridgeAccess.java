package online.yudream.base.plugin.rewarddelivery.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Properties;

/**
 * 发奖开关与游戏服令牌，来自宿主配置目录的 reward-delivery.properties。
 * 文件不存在、缺项或读不出来都按「关闭」处理；只存令牌的 SHA-256，不存原文。
 */
public final class BridgeAccess {
    private final Path file;

    public BridgeAccess() { this(Path.of(System.getProperty("reward.delivery.config", "/app/config/reward-delivery.properties"))); }

    public BridgeAccess(Path file) { this.file = file; }

    /** 导入旧站领奖记录之后才能打开；关闭期间三连照常核验和记录，只是不发。 */
    public boolean enabled() { return "true".equals(load().getProperty("enabled", "").trim()); }

    public boolean accepts(String token) {
        String expected = load().getProperty("bridgeTokenSha256", "").trim().toLowerCase(java.util.Locale.ROOT);
        if (!expected.matches("[0-9a-f]{64}") || token == null || token.length() < 32) return false;
        try {
            byte[] actual = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(HexFormat.of().parseHex(expected), actual);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private Properties load() {
        var values = new Properties();
        if (Files.isRegularFile(file)) try (var in = Files.newInputStream(file)) { values.load(in); } catch (IOException | IllegalArgumentException e) { return new Properties(); }
        return values;
    }
}
