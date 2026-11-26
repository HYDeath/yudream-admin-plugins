package online.yudream.base.plugin.geetest.interfaces.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.geetest.application.GeetestAuditService;
import online.yudream.base.plugin.geetest.application.GeetestChallengeService;
import online.yudream.base.plugin.geetest.application.GeetestRiskService;
import online.yudream.base.plugin.geetest.application.GeetestSettingsService;
import online.yudream.base.plugin.geetest.application.GeetestTicketService;
import online.yudream.base.plugin.geetest.application.GeetestValidateClient;
import online.yudream.base.plugin.geetest.application.GeetestVerdict;
import online.yudream.base.plugin.geetest.domain.GeetestSettings;
import online.yudream.base.plugin.geetest.domain.GeetestTicket;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 注册前的人机校验端点（匿名可达，permission 留空）。
 *
 * <p>接入顺序（前端）：GET {@code /public/config} 拿模式与 captchaId →
 * 在线模式用极验前端 SDK（initGeetest4）取四个参数，离线模式算本地挑战 →
 * POST {@code /public/verify} 换票据 → 带原样账号提交宿主注册接口，
 * 由 {@link online.yudream.base.plugin.geetest.application.GeetestRegisterGuard} 核销票据。</p>
 *
 * <p>全部端点不开权限，但按来源 IP 做风控与封禁；任何响应都不回显密钥。</p>
 */
public class GeetestCaptchaController {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final GeetestSettingsService settingsService;
    private final GeetestValidateClient validateClient;
    private final GeetestTicketService tickets;
    private final GeetestChallengeService challenges;
    private final GeetestRiskService risk;
    private final GeetestAuditService audit;

    public GeetestCaptchaController(GeetestSettingsService settingsService, GeetestValidateClient validateClient,
                                    GeetestTicketService tickets, GeetestChallengeService challenges,
                                    GeetestRiskService risk, GeetestAuditService audit) {
        this.settingsService = settingsService;
        this.validateClient = validateClient;
        this.tickets = tickets;
        this.challenges = challenges;
        this.risk = risk;
        this.audit = audit;
    }

    /** 前端初始化：告知当前模式；在线模式直接下发 captchaId（公开信息）。 */
    @PluginHttpEndpoint(method = "GET", path = "/public/config", wrapResult = false)
    public PluginHttpResponse config(PluginHttpRequest request) {
        GeetestSettings settings = settingsService.load();
        Map<String, Object> body = new LinkedHashMap<>();
        boolean required = settings.captchaRequired();
        body.put("required", required);
        body.put("mode", !required ? "disabled" : (settings.onlineAvailable() ? GeetestTicket.MODE_ONLINE
                : GeetestTicket.MODE_OFFLINE));
        body.put("captchaId", settings.onlineAvailable() ? settings.captchaId() : "");
        body.put("offlineDifficulty", 4);
        body.put("banned", risk.bannedSeconds(clientIp(request)) > 0);
        return PluginHttpResponse.rawJson(200, body);
    }

    /** 离线模式：按注册主体签发一次性挑战。 */
    @PluginHttpEndpoint(method = "POST", path = "/public/challenge", wrapResult = false)
    public PluginHttpResponse challenge(PluginHttpRequest request) {
        GeetestSettings settings = settingsService.load();
        if (!settings.captchaRequired()) {
            return error(400, "captcha_disabled", "本站未启用注册人机验证");
        }
        String ip = clientIp(request);
        if (isBanned(settings, ip)) {
            return banned(settings, ip);
        }
        Subject subject;
        try {
            subject = subjectOf(request);
        } catch (IllegalArgumentException e) {
            return error(400, "invalid_request", e.getMessage());
        }
        if (whitelisted(settings, ip, text(request, "uuid"))) {
            return PluginHttpResponse.rawJson(200, Map.of("whitelisted", true));
        }
        GeetestChallengeService.Challenge challenge =
                challenges.issue(subject.key(), 4);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("challengeId", challenge.challengeId());
        body.put("prefix", challenge.prefix());
        body.put("difficulty", challenge.difficulty());
        body.put("ttlSeconds", challenge.ttlSeconds());
        body.put("whitelisted", false);
        return PluginHttpResponse.rawJson(200, body);
    }

    /** 统一验证入口：在线走极验二次校验，离线校验本地挑战；成功即签发票据。 */
    @PluginHttpEndpoint(method = "POST", path = "/public/verify", wrapResult = false)
    public PluginHttpResponse verify(PluginHttpRequest request) {
        GeetestSettings settings = settingsService.load();
        if (!settings.captchaRequired()) {
            return error(400, "captcha_disabled", "本站未启用注册人机验证");
        }
        String ip = clientIp(request);
        if (isBanned(settings, ip)) {
            return banned(settings, ip);
        }

        Map<String, Object> payload;
        try {
            payload = JSON.readValue(request.body() == null ? "{}" : request.body(), Map.class);
        } catch (Exception e) {
            return error(400, "invalid_request", "请求格式不正确");
        }
        Subject subject;
        try {
            subject = subjectOf(payload);
        } catch (IllegalArgumentException e) {
            return error(400, "invalid_request", e.getMessage());
        }

        boolean whitelisted = whitelisted(settings, ip, str(payload.get("uuid")));
        if (whitelisted) {
            tickets.issue(subject.key(), GeetestTicket.MODE_ONLINE, ip, userAgent(request),
                    settings.ticketTtlSeconds(), "whitelist");
            return PluginHttpResponse.rawJson(200, successBody(settings));
        }

        GeetestVerdict verdict;
        String mode;
        if (settings.onlineAvailable()) {
            mode = GeetestTicket.MODE_ONLINE;
            Optional<String> key = settingsService.captchaKey();
            if (key.isEmpty()) {
                // 私钥在加载后被清掉：按离线策略处理，等同于服务不可用
                verdict = GeetestVerdict.UNAVAILABLE;
            } else {
                GeetestValidateClient.ValidationOutcome outcome = validateClient.validate(settings, key.get(), Map.of(
                        "lot_number", str(payload.get("lot_number")),
                        "captcha_output", str(payload.get("captcha_output")),
                        "pass_token", str(payload.get("pass_token")),
                        "gen_time", str(payload.get("gen_time"))));
                verdict = outcome.verdict();
            }
        } else {
            mode = GeetestTicket.MODE_OFFLINE;
            verdict = solveOffline(settings, subject, payload, ip);
        }

        if (verdict == GeetestVerdict.PASS) {
            String issued = tickets.issue(subject.key(), mode, ip, userAgent(request),
                    settings.ticketTtlSeconds(), "verified").id();
            risk.reset(ip);
            audit.recordSuccess(ip, mode, issued);
            return PluginHttpResponse.rawJson(200, successBody(settings));
        }
        if (verdict == GeetestVerdict.UNAVAILABLE) {
            // 极验不可达：按官方建议放行（fail-open），但打降级标记供审计追溯
            tickets.issue(subject.key(), GeetestTicket.MODE_DEGRADED, ip, userAgent(request),
                    settings.ticketTtlSeconds(), "geetest_unavailable");
            audit.recordDegraded(ip, "geetest_unavailable", mode);
            return PluginHttpResponse.rawJson(200, successBody(settings));
        }

        boolean nowBanned = applyFailure(settings, ip);
        audit.recordFailure(ip, "verdict_fail", mode, str(payload.get("lot_number")));
        if (nowBanned) {
            return banned(settings, ip);
        }
        return error(400, "captcha_failed", "人机验证未通过，请重试");
    }

    private GeetestVerdict solveOffline(GeetestSettings settings, Subject subject, Map<String, Object> payload, String ip) {
        if (!settings.offlineEnabled()) {
            return GeetestVerdict.FAIL;
        }
        Optional<String> failure = challenges.solve(
                str(payload.get("challengeId")), subject.key(), str(payload.get("nonce")));
        return failure.isEmpty() ? GeetestVerdict.PASS : GeetestVerdict.FAIL;
    }

    private Map<String, Object> successBody(GeetestSettings settings) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("verified", true);
        body.put("ticketTtlMs", settings.ticketTtlSeconds() * 1000L);
        return body;
    }

    private boolean applyFailure(GeetestSettings settings, String ip) {
        if (!settings.riskControlEnabled()) {
            return false;
        }
        return risk.recordFailure(ip, settings.maxFailures(), settings.banMinutes(), settings.failureWindowMinutes());
    }

    private boolean isBanned(GeetestSettings settings, String ip) {
        return settings.riskControlEnabled() && risk.bannedSeconds(ip) > 0;
    }

    private PluginHttpResponse banned(GeetestSettings settings, String ip) {
        long seconds = risk.bannedSeconds(ip);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "banned");
        body.put("message", "验证失败次数过多，请 " + Math.max(1, seconds / 60) + " 分钟后再试");
        body.put("retryAfterSeconds", seconds);
        return PluginHttpResponse.rawJson(429, body);
    }

    private boolean whitelisted(GeetestSettings settings, String ip, String uuid) {
        if (settings.whitelistIps().contains(ip)) {
            return true;
        }
        return uuid != null && !uuid.isBlank() && settings.whitelistUuids().contains(uuid.trim());
    }

    /** 注册主体必须与宿主注册请求的 username/email 一致，否则票据对不上账号。 */
    private Subject subjectOf(PluginHttpRequest request) {
        try {
            Map<?, ?> payload = JSON.readValue(request.body() == null ? "{}" : request.body(), Map.class);
            return subjectOf((Map<String, Object>) payload);
        } catch (Exception e) {
            throw new IllegalArgumentException("请求格式不正确");
        }
    }

    private Subject subjectOf(Map<String, Object> payload) {
        String username = str(payload.get("username")).trim();
        String email = str(payload.get("email")).trim();
        if (username.isEmpty() || email.isEmpty()) {
            throw new IllegalArgumentException("请填写用户名与邮箱后再完成人机验证");
        }
        return new Subject(username, email, GeetestTicket.subjectKey(username, email));
    }

    static String clientIp(PluginHttpRequest request) {
        String forwarded = firstHeader(request, "x-forwarded-for");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma < 0 ? forwarded : forwarded.substring(0, comma)).trim();
        }
        String realIp = firstHeader(request, "x-real-ip");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        String original = firstHeader(request, "x-original-forwarded-for");
        return original == null ? "" : original.trim().toLowerCase(Locale.ROOT);
    }

    private static String userAgent(PluginHttpRequest request) {
        String value = firstHeader(request, "user-agent");
        return value == null ? "" : value;
    }

    private static String firstHeader(PluginHttpRequest request, String name) {
        if (request.headers() == null) {
            return null;
        }
        for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                List<String> values = entry.getValue();
                return values == null || values.isEmpty() ? null : values.get(0);
            }
        }
        return null;
    }

    private static String text(PluginHttpRequest request, String key) {
        try {
            Map<?, ?> payload = JSON.readValue(request.body() == null ? "{}" : request.body(), Map.class);
            return str(payload.get(key));
        } catch (Exception e) {
            return "";
        }
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private PluginHttpResponse error(int status, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        body.put("message", message);
        return PluginHttpResponse.rawJson(status, body);
    }

    private record Subject(String username, String email, String key) {
    }
}
