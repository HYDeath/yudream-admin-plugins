package online.yudream.base.plugin.accountidentity.application;

import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Secret used only by the YGLogin bridge; never returned to clients. */
public final class IdentitySettings {
    private static final String COLLECTION = "identity_settings";
    private static final String DOCUMENT = "global";
    private static final String SECRET = "identity-bridge-token";

    private final PluginContext context;
    private final PluginDocumentStore documents;
    private volatile String bridgeToken;

    public IdentitySettings(PluginContext context) {
        this.context = context;
        this.documents = context.documents();
        this.bridgeToken = context.secrets().get(SECRET)
                .map(bytes -> new String(bytes, StandardCharsets.UTF_8)).orElse("");
    }

    public boolean bridgeConfigured() {
        return !bridgeToken.isBlank();
    }

    public synchronized void updateBridgeToken(String token) {
        String value = token == null ? "" : token.trim();
        if (!value.isEmpty() && (value.length() < 32 || value.length() > 512 || !value.matches("[!-~]+"))) {
            throw new IllegalArgumentException("桥接令牌应为 32~512 位无空格 ASCII 字符，请使用随机生成的独立令牌");
        }
        if (!value.equals(bridgeToken)) {
            if (value.isBlank()) context.secrets().delete(SECRET);
            else context.secrets().put(SECRET, value.getBytes(StandardCharsets.UTF_8));
            bridgeToken = value;
        }
        documents.save(COLLECTION, DOCUMENT, Map.of("configured", !value.isBlank()));
    }

    public boolean matches(String token) {
        return bridgeConfigured() && java.security.MessageDigest.isEqual(
                bridgeToken.getBytes(StandardCharsets.UTF_8),
                (token == null ? "" : token.trim()).getBytes(StandardCharsets.UTF_8));
    }

    public Map<String, Object> view() {
        return Map.of("bridgeTokenConfigured", bridgeConfigured());
    }
}
