package online.yudream.base.plugin.geetest.domain;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 人机验证配置快照。
 *
 * <p>{@code captchaKey} 不在此记录内：私钥只存 {@code PluginSecretStore}，
 * 配置文档只保存 {@code captchaKeyConfigured} 布尔位供后台显示「已配置/未配置」，
 * 保证落盘文档与后台接口都不会出现密钥。</p>
 */
public record GeetestSettings(
        boolean enabled,
        String captchaId,
        boolean captchaKeyConfigured,
        boolean offlineEnabled,
        boolean riskControlEnabled,
        int maxFailures,
        int banMinutes,
        Set<String> whitelistIps,
        Set<String> whitelistUuids,
        int validateTimeoutMs,
        int validateRetry,
        String validateEndpoint,
        int ticketTtlSeconds,
        int failureWindowMinutes
) {

    /** 极验官方二次校验地址（HTTPS；官方文档给出的 http 地址同样可用，此处默认安全传输）。 */
    public static final String DEFAULT_ENDPOINT = "https://gcaptcha4.geetest.com/validate";

    public GeetestSettings {
        captchaId = captchaId == null ? "" : captchaId.trim();
        whitelistIps = whitelistIps == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(whitelistIps));
        whitelistUuids = whitelistUuids == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(whitelistUuids));
        validateEndpoint = normalizeEndpoint(validateEndpoint);
        validateTimeoutMs = clamp(validateTimeoutMs, 200, 15_000, 3_000);
        validateRetry = clamp(validateRetry, 0, 3, 1);
        maxFailures = clamp(maxFailures, 1, 1_000, 5);
        banMinutes = clamp(banMinutes, 1, 43_200, 30);
        ticketTtlSeconds = clamp(ticketTtlSeconds, 30, 3_600, 300);
        failureWindowMinutes = clamp(failureWindowMinutes, 1, 1_440, 30);
        if (validateEndpoint.isBlank()) {
            validateEndpoint = DEFAULT_ENDPOINT;
        }
    }

    /** 全新安装的默认值：开关关闭，避免未配置 captchaId 的站点把注册打挂。 */
    public static GeetestSettings defaults() {
        return new GeetestSettings(false, "", false, false, true, 5, 30,
                Set.of(), Set.of(), 3_000, 1, DEFAULT_ENDPOINT, 300, 30);
    }

    public GeetestSettings withCaptchaKeyConfigured(boolean configured) {
        return new GeetestSettings(enabled, captchaId, configured, offlineEnabled, riskControlEnabled,
                maxFailures, banMinutes, whitelistIps, whitelistUuids, validateTimeoutMs, validateRetry,
                validateEndpoint, ticketTtlSeconds, failureWindowMinutes);
    }

    public GeetestSettings withCaptchaId(String value) {
        return new GeetestSettings(enabled, value, captchaKeyConfigured, offlineEnabled, riskControlEnabled,
                maxFailures, banMinutes, whitelistIps, whitelistUuids, validateTimeoutMs, validateRetry,
                validateEndpoint, ticketTtlSeconds, failureWindowMinutes);
    }

    /** 在线模式可用：开关打开、captchaId 与私钥都已配置。 */
    public boolean onlineAvailable() {
        return enabled && !captchaId.isBlank() && captchaKeyConfigured;
    }

    /** 当前生效模式：在线校验收关或缺少凭据时，由离线开关决定是否走本地兜底；都关则整体不拦。 */
    public boolean captchaRequired() {
        return onlineAvailable() || (enabled && offlineEnabled);
    }

    private static String normalizeEndpoint(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_ENDPOINT;
        }
        return value.trim();
    }

    private static int clamp(int value, int min, int max, int fallback) {
        if (value <= 0) {
            return fallback;
        }
        return Math.min(max, Math.max(min, value));
    }
}
