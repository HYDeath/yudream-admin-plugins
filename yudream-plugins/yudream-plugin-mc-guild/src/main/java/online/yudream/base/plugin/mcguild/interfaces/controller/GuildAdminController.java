package online.yudream.base.plugin.mcguild.interfaces.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.mcguild.application.service.GuildBindingService;
import online.yudream.base.plugin.mcguild.application.service.GuildLogoService;
import online.yudream.base.plugin.mcguild.application.service.GuildQueryService;
import online.yudream.base.plugin.mcguild.application.service.GuildSettingsService;
import online.yudream.base.plugin.mcguild.application.service.GuildSyncService;
import online.yudream.base.plugin.mcguild.bootstrap.McGuildPlugin;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildBinding;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;
import online.yudream.base.plugin.mcguild.interfaces.support.HttpSupport;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

/**
 * 管理面（/admin/**）：配置、同步与绑定审核。
 *
 * <p>管理权限只决定「能不能进来」，不改变用户在 /me/** 里看到的范围；
 * 这两个面用独立的 controller 与独立的权限常量，不做权限分支合流。</p>
 */
public class GuildAdminController {

    private final GuildSettingsService settingsService;
    private final GuildSyncService syncService;
    private final GuildBindingService bindings;
    private final GuildLogoService logos;
    private final GuildQueryService query;

    public GuildAdminController(GuildSettingsService settingsService, GuildSyncService syncService,
                                GuildBindingService bindings, GuildLogoService logos, GuildQueryService query) {
        this.settingsService = settingsService;
        this.syncService = syncService;
        this.bindings = bindings;
        this.logos = logos;
        this.query = query;
    }

    /* ---------- 概览与设置 ---------- */

    @PluginHttpEndpoint(method = "GET", path = "/admin/overview", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse overview() {
        GuildSettings settings = settingsService.settings();
        var state = query.syncState();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("guildCount", state.guildCount());
        body.put("memberCount", state.memberCount());
        body.put("lastSyncedAt", state.lastSyncedAt());
        body.put("lastSyncOk", state.ok());
        body.put("lastSyncMessage", state.message());
        body.put("lastSyncSource", state.source());
        body.put("configuredSourceUrl", settings.sourceUrl());
        body.put("syncIntervalMinutes", settings.syncIntervalMinutes());
        body.put("pendingBindings", bindings.count(GuildBinding.PENDING));
        body.put("approvedBindings", bindings.count(GuildBinding.APPROVED));
        return PluginHttpResponse.ok(body);
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/settings", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse settings() {
        return PluginHttpResponse.ok(settingsView(settingsService.settings()));
    }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/settings", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse saveSettings(PluginHttpRequest request) {
        try {
            Map<String, Object> body = read(request.body());
            GuildSettings current = settingsService.settings();
            GuildSettings next = new GuildSettings(
                    bool(body, "publicEnabled", current.publicEnabled()),
                    text(body, "siteTitle", current.siteTitle()),
                    text(body, "defaultSort", current.defaultSort()),
                    text(body, "leaderTerm", current.leaderTerm()),
                    text(body, "officerTerm", current.officerTerm()),
                    text(body, "memberTerm", current.memberTerm()),
                    text(body, "defaultRoleTerm", current.defaultRoleTerm()),
                    list(body, "leaderRanks", current.leaderRanks()),
                    list(body, "officerRanks", current.officerRanks()),
                    text(body, "sourceUrl", current.sourceUrl()),
                    integer(body, "syncIntervalMinutes", current.syncIntervalMinutes()),
                    bool(body, "logoUploadEnabled", current.logoUploadEnabled()),
                    bool(body, "bindingApprovalRequired", current.bindingApprovalRequired()),
                    integer(body, "logoMaxBytes", current.logoMaxBytes()),
                    integer(body, "logoMaxPixels", current.logoMaxPixels()),
                    list(body, "logoAllowedTypes", current.logoAllowedTypes()),
                    list(body, "logoUploadRoles", current.logoUploadRoles()));
            return PluginHttpResponse.ok(settingsView(settingsService.save(next)));
        } catch (RuntimeException e) {
            return HttpSupport.handle(e);
        }
    }

    /* ---------- 同步 ---------- */

    /** 立即从配置地址拉取。 */
    @PluginHttpEndpoint(method = "POST", path = "/admin/sync/pull", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse pull() {
        try {
            return PluginHttpResponse.ok(syncService.pullFromSource());
        } catch (RuntimeException e) {
            return HttpSupport.handle(e);
        }
    }

    /**
     * 接口推送：请求体可以是导出 JSON 本身（数组或 {guilds:[...]}），
     * 也可以是 {"json": "<导出 JSON 文本>"} 包一层——宿主请求层会对对象载荷做序列化/加密，
     * 前端与脚本用后一种更稳。
     */
    @PluginHttpEndpoint(method = "POST", path = "/admin/sync/push", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse push(PluginHttpRequest request) {
        try {
            String body = request.body();
            String json = body;
            if (body != null && body.trim().startsWith("{")) {
                Map<String, Object> wrapper = read(body);
                Object inner = wrapper.get("json");
                if (inner != null) {
                    json = String.valueOf(inner);
                }
            }
            return PluginHttpResponse.ok(syncService.ingest(json, "manual"));
        } catch (RuntimeException e) {
            return HttpSupport.handle(e);
        }
    }

    /** 文件上传同步：multipart 的 file 字段为导出 JSON。 */
    @PluginHttpEndpoint(method = "POST", path = "/admin/sync/upload", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse upload(PluginHttpRequest request) {
        PluginHttpPart file = findFile(request);
        if (file == null) {
            return HttpSupport.badRequest("请选择公会数据导出文件（字段名 file）");
        }
        try {
            String json = new String(file.data(), java.nio.charset.StandardCharsets.UTF_8);
            return PluginHttpResponse.ok(syncService.ingest(json, "upload"));
        } catch (RuntimeException e) {
            return HttpSupport.handle(e);
        }
    }

    /* ---------- 公会与 LOGO ---------- */

    @PluginHttpEndpoint(method = "GET", path = "/admin/guilds", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse guilds(PluginHttpRequest request) {
        return PluginHttpResponse.ok(query.list(HttpSupport.query(request, "keyword"),
                HttpSupport.query(request, "sort"), HttpSupport.page(request), HttpSupport.size(request, 20)));
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/guilds/{guildId}/logo", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse uploadLogo(PluginHttpRequest request) {
        String guildId = HttpSupport.path(request, 2);
        PluginHttpPart file = findFile(request);
        if (file == null) {
            return HttpSupport.badRequest("请选择要上传的图片（字段名 file）");
        }
        try {
            GuildLogoService.LogoResult result = logos.uploadAsAdmin(guildId, file.data(), file.contentType());
            return PluginHttpResponse.ok(Map.of("guildId", guildId, "width", result.width(),
                    "height", result.height(), "bytes", result.bytes()));
        } catch (RuntimeException e) {
            return HttpSupport.handle(e);
        }
    }

    @PluginHttpEndpoint(method = "DELETE", path = "/admin/guilds/{guildId}/logo", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse deleteLogo(PluginHttpRequest request) {
        try {
            logos.removeAsAdmin(HttpSupport.path(request, 2));
            return PluginHttpResponse.ok(Map.of("deleted", true));
        } catch (RuntimeException e) {
            return HttpSupport.handle(e);
        }
    }

    /* ---------- 绑定审核 ---------- */

    @PluginHttpEndpoint(method = "GET", path = "/admin/bindings", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse bindingList(PluginHttpRequest request) {
        String status = HttpSupport.query(request, "status");
        int page = HttpSupport.page(request);
        int size = HttpSupport.size(request, 20);
        List<Map<String, Object>> records = bindings.list(status, page, size).stream()
                .map(this::bindingView).toList();
        return PluginHttpResponse.ok(Map.of("records", records, "total", bindings.count(status)));
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/bindings/{userId}/approve", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse approve(PluginHttpRequest request) {
        return review(request, true);
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/bindings/{userId}/reject", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse reject(PluginHttpRequest request) {
        return review(request, false);
    }

    /** 管理员直接绑定（用于玩家无法自助通过的场景）。 */
    @PluginHttpEndpoint(method = "POST", path = "/admin/bindings/{userId}/bind", permission = McGuildPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse bind(PluginHttpRequest request) {
        String userId = HttpSupport.path(request, 2);
        try {
            Map<String, Object> body = read(request.body());
            GuildBinding binding = bindings.bindByAdmin(userId, text(body, "playerUuid", ""), true,
                    HttpSupport.userId(request));
            return PluginHttpResponse.ok(bindingView(binding));
        } catch (RuntimeException e) {
            return HttpSupport.handle(e);
        }
    }

    private PluginHttpResponse review(PluginHttpRequest request, boolean approve) {
        String userId = HttpSupport.path(request, 2);
        try {
            return PluginHttpResponse.ok(bindingView(bindings.review(userId, approve, HttpSupport.userId(request))));
        } catch (RuntimeException e) {
            return HttpSupport.handle(e);
        }
    }

    private Map<String, Object> bindingView(GuildBinding binding) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("userId", binding.userId());
        row.put("playerUuid", binding.playerUuid());
        row.put("playerName", binding.playerName());
        row.put("status", binding.status());
        row.put("statusLabel", binding.statusLabel());
        row.put("guildId", binding.guildId());
        row.put("requestedAt", binding.requestedAt());
        row.put("reviewedAt", binding.reviewedAt());
        row.put("reviewedBy", binding.reviewedBy());
        return row;
    }

    private Map<String, Object> settingsView(GuildSettings settings) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("publicEnabled", settings.publicEnabled());
        row.put("siteTitle", settings.siteTitle());
        row.put("defaultSort", settings.defaultSort());
        row.put("leaderTerm", settings.leaderTerm());
        row.put("officerTerm", settings.officerTerm());
        row.put("memberTerm", settings.memberTerm());
        row.put("defaultRoleTerm", settings.defaultRoleTerm());
        row.put("leaderRanks", settings.leaderRanks());
        row.put("officerRanks", settings.officerRanks());
        row.put("sourceUrl", settings.sourceUrl());
        row.put("syncIntervalMinutes", settings.syncIntervalMinutes());
        row.put("logoUploadEnabled", settings.logoUploadEnabled());
        row.put("bindingApprovalRequired", settings.bindingApprovalRequired());
        row.put("logoMaxBytes", settings.logoMaxBytes());
        row.put("logoMaxPixels", settings.logoMaxPixels());
        row.put("logoAllowedTypes", settings.logoAllowedTypes());
        row.put("logoUploadRoles", settings.logoUploadRoles());
        row.put("terms", settings.terms());
        return row;
    }

    private PluginHttpPart findFile(PluginHttpRequest request) {
        if (request.parts() == null || request.parts().isEmpty()) {
            return null;
        }
        for (PluginHttpPart part : request.parts().values()) {
            if (part != null && part.isFile()) {
                return part;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> read(String body) {
        if (body == null || body.isBlank()) {
            return Map.of();
        }
        try {
            return MAPPER.readValue(body, Map.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("请求内容不是合法 JSON");
        }
    }

    private String text(Map<String, Object> body, String key, String fallback) {
        Object value = body.get(key);
        return value == null ? fallback : String.valueOf(value).trim();
    }

    private boolean bool(Map<String, Object> body, String key, boolean fallback) {
        Object value = body.get(key);
        if (value instanceof Boolean flag) {
            return flag;
        }
        return value == null ? fallback : "true".equalsIgnoreCase(String.valueOf(value).trim());
    }

    private int integer(Map<String, Object> body, String key, int fallback) {
        Object value = body.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private List<String> list(Map<String, Object> body, String key, List<String> fallback) {
        Object value = body.get(key);
        if (!(value instanceof List<?> raw)) {
            return fallback;
        }
        List<String> result = new java.util.ArrayList<>();
        for (Object item : raw) {
            if (item != null && !String.valueOf(item).isBlank()) {
                result.add(String.valueOf(item).trim());
            }
        }
        return result;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();
}
