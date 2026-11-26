package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.geetest.domain.GeetestSettings;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 测试共用替身。 */
public final class TestSupport {

    /** 假私钥：一旦出现在任何审计/响应/日志里，测试就会失败。 */
    public static final String CAPTCHA_KEY = "fake-captcha-key-for-tests";
    public static final String CAPTCHA_ID = "fake-captcha-id";

    private TestSupport() {
    }

    public static GeetestSettings online(String endpoint) {
        return new GeetestSettings(true, CAPTCHA_ID, true, false, true, 5, 30,
                Set.of(), Set.of(), 800, 0, endpoint, 300, 30);
    }

    public static GeetestSettings offline() {
        return new GeetestSettings(true, "", false, true, true, 5, 30,
                Set.of(), Set.of(), 800, 0, GeetestSettings.DEFAULT_ENDPOINT, 300, 30);
    }

    public static GeetestSettings disabled() {
        return GeetestSettings.defaults();
    }

    /** 内存密钥存储，语义对齐宿主（put/get/delete）。 */
    public static final class MemorySecretStore implements PluginSecretStore {

        private final Map<String, byte[]> values = new LinkedHashMap<>();

        @Override
        public void put(String key, byte[] secret) {
            values.put(key, secret.clone());
        }

        @Override
        public Optional<byte[]> get(String key) {
            return Optional.ofNullable(values.get(key)).map(byte[]::clone);
        }

        @Override
        public boolean delete(String key) {
            return values.remove(key) != null;
        }
    }
}
