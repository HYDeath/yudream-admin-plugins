package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.geetest.domain.GeetestSettings;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 配置读写。
 *
 * <p>存储分层是刻意的：能公开的（captchaId、开关、阈值、白名单）进
 * {@link PluginDocumentStore} 的 {@value #COLLECTION} 文档；私钥只进
 * {@link PluginSecretStore}（宿主加密存储），且**只写不读回**业务侧——
 * 除了计算 sign_token 的那一刻。</p>
 */
public class GeetestSettingsService {

    public static final String COLLECTION = "geetest_settings";
    public static final String DOCUMENT_ID = "default";
    /** 私钥在 secret store 的键名。 */
    public static final String SECRET_KEY = "captcha_key";
    /** 未配置宿主 secret store 时的环境变量兜底（部署侧注入，不进仓库）。 */
    public static final String SECRET_ENV = "YUDREAM_GEETEST_CAPTCHA_KEY";

    private final PluginDocumentStore documents;
    private final PluginSecretStore secrets;

    public GeetestSettingsService(PluginDocumentStore documents, PluginSecretStore secrets) {
        this.documents = documents;
        this.secrets = secrets;
    }

    public GeetestSettings load() {
        Map<String, Object> doc = documents.findById(COLLECTION, DOCUMENT_ID).orElse(null);
        GeetestSettings settings = doc == null ? GeetestSettings.defaults() : fromDocument(doc);
        return settings.withCaptchaKeyConfigured(captchaKey().isPresent());
    }

    /** 私钥：secret store 优先，其次环境变量；两者都没有则 empty（在线校验不可用）。 */
    public Optional<String> captchaKey() {
        try {
            Optional<byte[]> stored = secrets.get(SECRET_KEY);
            if (stored.isPresent() && stored.get().length > 0) {
                String value = new String(stored.get(), StandardCharsets.UTF_8).trim();
                if (!value.isEmpty()) {
                    return Optional.of(value);
                }
            }
        } catch (RuntimeException ignored) {
            // 旧宿主无 secret store：回退环境变量，不因此炸掉启用流程
        }
        String fromEnv = System.getenv(SECRET_ENV);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return Optional.of(fromEnv.trim());
        }
        return Optional.empty();
    }

    /**
     * 保存配置。
     *
     * @param captchaKey 传 null 表示「不改动已有私钥」；传空串表示清除
     */
    public GeetestSettings save(GeetestSettings settings, String captchaKey) {
        if (captchaKey != null) {
            if (captchaKey.isBlank()) {
                secrets.delete(SECRET_KEY);
            } else {
                secrets.put(SECRET_KEY, captchaKey.trim().getBytes(StandardCharsets.UTF_8));
            }
        }
        documents.save(COLLECTION, DOCUMENT_ID, toDocument(settings));
        return load();
    }

    /** 返回给后台的视图：密钥永远只以布尔位出现。 */
    public Map<String, Object> toView(GeetestSettings settings) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("enabled", settings.enabled());
        view.put("captchaId", settings.captchaId());
        view.put("captchaKeyConfigured", settings.captchaKeyConfigured());
        view.put("offlineEnabled", settings.offlineEnabled());
        view.put("riskControlEnabled", settings.riskControlEnabled());
        view.put("maxFailures", settings.maxFailures());
        view.put("banMinutes", settings.banMinutes());
        view.put("whitelistIps", new ArrayList<>(settings.whitelistIps()));
        view.put("whitelistUuids", new ArrayList<>(settings.whitelistUuids()));
        view.put("validateTimeoutMs", settings.validateTimeoutMs());
        view.put("validateRetry", settings.validateRetry());
        view.put("validateEndpoint", settings.validateEndpoint());
        view.put("ticketTtlSeconds", settings.ticketTtlSeconds());
        view.put("failureWindowMinutes", settings.failureWindowMinutes());
        return view;
    }

    private Map<String, Object> toDocument(GeetestSettings settings) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("enabled", settings.enabled());
        doc.put("captchaId", settings.captchaId());
        doc.put("offlineEnabled", settings.offlineEnabled());
        doc.put("riskControlEnabled", settings.riskControlEnabled());
        doc.put("maxFailures", settings.maxFailures());
        doc.put("banMinutes", settings.banMinutes());
        doc.put("whitelistIps", new ArrayList<>(settings.whitelistIps()));
        doc.put("whitelistUuids", new ArrayList<>(settings.whitelistUuids()));
        doc.put("validateTimeoutMs", settings.validateTimeoutMs());
        doc.put("validateRetry", settings.validateRetry());
        doc.put("validateEndpoint", settings.validateEndpoint());
        doc.put("ticketTtlSeconds", settings.ticketTtlSeconds());
        doc.put("failureWindowMinutes", settings.failureWindowMinutes());
        return doc;
    }

    private GeetestSettings fromDocument(Map<String, Object> doc) {
        GeetestSettings defaults = GeetestSettings.defaults();
        return new GeetestSettings(
                bool(doc, "enabled", defaults.enabled()),
                text(doc, "captchaId", defaults.captchaId()),
                false,
                bool(doc, "offlineEnabled", defaults.offlineEnabled()),
                bool(doc, "riskControlEnabled", defaults.riskControlEnabled()),
                number(doc, "maxFailures", defaults.maxFailures()),
                number(doc, "banMinutes", defaults.banMinutes()),
                textSet(doc, "whitelistIps"),
                textSet(doc, "whitelistUuids"),
                number(doc, "validateTimeoutMs", defaults.validateTimeoutMs()),
                number(doc, "validateRetry", defaults.validateRetry()),
                text(doc, "validateEndpoint", defaults.validateEndpoint()),
                number(doc, "ticketTtlSeconds", defaults.ticketTtlSeconds()),
                number(doc, "failureWindowMinutes", defaults.failureWindowMinutes()));
    }

    private static boolean bool(Map<String, Object> doc, String key, boolean fallback) {
        Object value = doc.get(key);
        if (value instanceof Boolean b) {
            return b;
        }
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }

    private static String text(Map<String, Object> doc, String key, String fallback) {
        Object value = doc.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    private static int number(Map<String, Object> doc, String key, int fallback) {
        Object value = doc.get(key);
        if (value instanceof Number n) {
            return n.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Set<String> textSet(Map<String, Object> doc, String key) {
        Object value = doc.get(key);
        if (!(value instanceof Collection<?> items)) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (Object item : items) {
            if (item != null && !String.valueOf(item).isBlank()) {
                out.add(String.valueOf(item).trim());
            }
        }
        return out;
    }

    /** 供测试注入环境变量兜底之外的场景。 */
    static List<String> allowedKeys() {
        return List.of(SECRET_KEY, SECRET_ENV);
    }
}
