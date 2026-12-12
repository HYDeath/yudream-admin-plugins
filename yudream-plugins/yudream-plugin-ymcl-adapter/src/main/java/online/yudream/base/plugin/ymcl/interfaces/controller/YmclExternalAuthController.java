package online.yudream.base.plugin.ymcl.interfaces.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * YAP 第三方登录桥：把宿主 `/api/external-login/**` 聚合为启动器可轮询的
 * begin/poll 流。begin 生成 flow 并返回宿主 authorize URL；用户在浏览器完成
 * 第三方授权后，站点回调页通过 flow-owner 确认归属再转给 landing。
 * 兼容提供方直接回调 landing 的站点：未知 state 转回网页回调页。
 * landing 调宿主 callback 换取会话后写入 flow，启动器 poll 即可完成登录。
 */
public class YmclExternalAuthController {

    private static final String FLOW_COLLECTION = "ymcl_external_flows";
    private static final long FLOW_TTL_SECONDS = 600;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final PluginDocumentStore documents;
    private final YmclCapabilitiesController capabilities;

    public YmclExternalAuthController(PluginDocumentStore documents, YmclCapabilitiesController capabilities) {
        this.documents = documents;
        this.capabilities = capabilities;
    }

    // ------------------------------------------------------------------
    // GET /v1/auth/external/providers — 启用中的第三方登录列表
    // ------------------------------------------------------------------
    @PluginHttpEndpoint(method = "GET", path = "/v1/auth/external/providers", wrapResult = false)
    public PluginHttpResponse providers(PluginHttpRequest request) {
        String origin = capabilities.resolveEffectiveOrigin(request);
        try {
            if (capabilities.qqOnly()) {
                JsonNode status = getJson(origin + "/api/external-login/qq-oauth/status").path("data");
                if (!status.isBoolean()) throw new IllegalStateException("QQ 登录状态格式错误");
                return PluginHttpResponse.rawJson(200, Map.of("providers", status.booleanValue()
                        ? List.of(Map.of("code", "qq-oauth", "name", "QQ", "types", List.of("oauth2"))) : List.of()));
            }
            JsonNode data = getJson(origin + "/api/external-login/providers");
            List<Map<String, Object>> providers = new ArrayList<>();
            JsonNode list = data.path("data").isArray() ? data.get("data") : data.path("providers");
            if (list.isArray()) {
                for (JsonNode node : list) {
                    if (!node.path("enabled").asBoolean(true)) {
                        continue;
                    }
                    String code = text(node, "code");
                    if (code == null || code.isBlank()) continue;
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("code", code);
                    item.put("name", text(node, "name") == null ? code : text(node, "name"));
                    List<String> types = splitTypes(text(node, "supportedTypes"));
                    if (!types.isEmpty()) item.put("types", types);
                    String icon = text(node, "icon");
                    if (icon != null && !icon.isBlank()) item.put("icon", icon);
                    providers.add(item);
                }
            }
            return PluginHttpResponse.rawJson(200, Map.of("providers", providers));
        } catch (Exception error) {
            return badRequest(502, "providers_unavailable", "暂时无法读取第三方登录方式，请稍后重试。");
        }
    }

    // ------------------------------------------------------------------
    // GET /v1/auth/external/{provider}/begin — 开始一次外部登录
    // ------------------------------------------------------------------
    @PluginHttpEndpoint(method = "GET", path = "/v1/auth/external/{provider}/begin", wrapResult = false)
    public PluginHttpResponse begin(PluginHttpRequest request) {
        String origin = capabilities.resolveEffectiveOrigin(request);
        String provider = segment(request.path(), 4);
        if (provider == null || provider.isBlank()) {
            return badRequest(400, "invalid_provider", "provider is required");
        }
        String type = firstQuery(request, "type");
        if (capabilities.qqOnly()) {
            if (!"qq-oauth".equals(provider) || (type != null && !type.isBlank() && !"oauth2".equals(type))) {
                return badRequest(400, "invalid_provider", "此站点仅支持 QQ 登录");
            }
            type = "oauth2";
        }
        if (type == null || type.isBlank()) {
            try {
                type = defaultType(origin, provider);
            } catch (Exception error) {
                return badRequest(502, "authorize_failed",
                        "确定登录方式失败：" + error.getMessage());
            }
        }
        try {
            String authorizeUrl = origin + "/api/external-login/"
                    + URLEncoder.encode(provider, StandardCharsets.UTF_8) + "/"
                    + URLEncoder.encode(type, StandardCharsets.UTF_8) + "/authorize";
            JsonNode authorize = getJson(authorizeUrl);
            JsonNode data = authorize.path("data");
            String authorizationUrl = text(data, "authorizationUrl");
            if (authorizationUrl == null || authorizationUrl.isBlank()) {
                authorizationUrl = text(data, "authorization_url");
            }
            if (authorizationUrl == null || authorizationUrl.isBlank()) {
                return badRequest(502, "authorize_failed", "宿主未返回第三方授权地址");
            }
            String hostState = text(data, "state");
            if (hostState == null || hostState.isBlank()) {
                return badRequest(502, "authorize_failed", "授权响应缺少登录状态，请重试。");
            }
            String flowId = UUID.randomUUID().toString().replace("-", "");
            Map<String, Object> flow = new LinkedHashMap<>();
            flow.put("id", flowId);
            flow.put("provider", provider);
            flow.put("type", type);
            flow.put("status", "pending");
            flow.put("createdAt", Instant.now().toEpochMilli());
            flow.put("state", hostState);
            documents.save(FLOW_COLLECTION, flowId, flow);
            try {
                documents.save(FLOW_COLLECTION, "state:" + hostState, Map.of("flowId", flowId));
            } catch (RuntimeException e) {
                documents.delete(FLOW_COLLECTION, flowId);
                throw e;
            }
            return privateJson(Map.of(
                    "flow_id", flowId,
                    "authorize_url", authorizationUrl
            ));
        } catch (Exception error) {
            return badRequest(502, "authorize_failed", "暂时无法发起授权，请稍后重试。");
        }
    }

    // ------------------------------------------------------------------
    // GET /v1/auth/external/{provider}/poll?flowId= — 轮询登录结果
    // ------------------------------------------------------------------
    @PluginHttpEndpoint(method = "GET", path = "/v1/auth/external/{provider}/poll", wrapResult = false)
    public synchronized PluginHttpResponse poll(PluginHttpRequest request) {
        String flowId = firstQuery(request, "flowId");
        if (flowId == null || flowId.isBlank()) {
            return badRequest(400, "invalid_flow", "flowId is required");
        }
        Map<String, Object> flow = activeFlow(flowId);
        if (flow == null || !flow.get("provider").equals(segment(request.path(), 4)) || !allowed(flow)) {
            return privateJson(Map.of("status", "expired"));
        }
        String status = String.valueOf(flow.getOrDefault("status", "pending"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        if ("completed".equals(status)) {
            body.put("access_token", flow.get("access_token"));
            body.put("refresh_token", flow.get("refresh_token"));
            body.put("expires_in", flow.get("expires_in"));
        }
        if ("bind_required".equals(status)) {
            body.put("claim_token", flow.get("claim_token"));
            body.put("message", flow.get("message"));
        }
        if ("error".equals(status)) {
            body.put("message", flow.get("message"));
        }
        if (!"pending".equals(status)) {
            documents.delete(FLOW_COLLECTION, flowId);
        }
        return privateJson(body);
    }

    // ------------------------------------------------------------------
    // GET /v1/auth/external/flow-owner?state= — 站点回调页的分流询问
    // ------------------------------------------------------------------
    /**
     * 站点网页回调页处理回调前询问：该 state 是否由启动器发起（本插件 flow 库
     * 持有）。命中则页面把浏览器转交本插件 landing；未命中或本插件未安装/未启用
     * 时页面按原流程处理——宿主代码、站点配置与网页登录流程均零改动。
     */
    @PluginHttpEndpoint(method = "GET", path = "/v1/auth/external/flow-owner", wrapResult = false)
    public PluginHttpResponse flowOwner(PluginHttpRequest request) {
        String state = firstQuery(request, "state");
        if (state == null || state.isBlank()) {
            return badRequest(400, "invalid_state", "state is required");
        }
        Map<String, Object> flow = pendingFlow(state, false);
        return privateJson(Map.of("owned", flow != null && allowed(flow)));
    }

    // ------------------------------------------------------------------
    // GET /v1/auth/external/landing — 第三方授权回跳落点
    // ------------------------------------------------------------------
    @PluginHttpEndpoint(method = "GET", path = "/v1/auth/external/landing", wrapResult = false)
    public PluginHttpResponse landing(PluginHttpRequest request) {
        String code = firstQuery(request, "code");
        String ticket = firstQuery(request, "ticket");
        String credential = code != null && !code.isBlank() ? code : ticket;
        String state = firstQuery(request, "state");
        String provider = firstQuery(request, "provider");
        String type = firstQuery(request, "type");
        if (credential == null || credential.isBlank() || state == null || state.isBlank()) {
            return html(400, "第三方登录回调缺少 code/ticket 或 state 参数。");
        }
        String origin = capabilities.resolveEffectiveOrigin(request);
        Map<String, Object> flow = pendingFlow(state, true);
        if (flow == null) {
            if (capabilities.qqOnly()) return html(410, "授权已失效，请回到启动器重新登录。");
            return redirect(origin + "/external-login/callback" + queryString(request));
        }
        String flowId = (String) flow.get("id");
        try {
            if (!allowed(flow)) return html(400, "此站点仅支持 QQ 登录，请重新发起授权。");
            boolean qqFlow = "qq-oauth".equals(flow.get("provider")) && capabilities.qqOnly();
            StringBuilder url = new StringBuilder(origin)
                    .append(qqFlow ? "/api/external-login/qq-oauth/oauth2/callback?state=" : "/api/external-login/callback?state=")
                    .append(URLEncoder.encode(state, StandardCharsets.UTF_8))
                    .append("&code=")
                    .append(URLEncoder.encode(credential, StandardCharsets.UTF_8));
            if (provider != null && !provider.isBlank()) {
                url.append("&provider=").append(URLEncoder.encode(provider, StandardCharsets.UTF_8));
            }
            if (type != null && !type.isBlank()) {
                url.append("&type=").append(URLEncoder.encode(type, StandardCharsets.UTF_8));
            }
            JsonNode response = getJson(url.toString());
            JsonNode data = response.path("data");
            String outcome = text(data, "outcome");
            if ("LOGIN".equalsIgnoreCase(outcome)) {
                JsonNode session = data.path("session");
                String token = text(session, "token");
                if (token == null || token.isBlank()) token = text(session, "accessToken");
                if (token == null || token.isBlank()) throw new IllegalStateException("Missing session");
                flow.put("status", "completed");
                flow.put("access_token", token);
                flow.put("refresh_token", text(session, "refreshToken") == null ? text(session, "refresh_token") : text(session, "refreshToken"));
                flow.put("expires_in", session.path("expiresIn").isMissingNode()
                        ? session.path("expires_in").asLong(86400)
                        : session.path("expiresIn").asLong(86400));
                documents.save(FLOW_COLLECTION, flowId, flow);
                // 深链回启动器：OS 把 ymcl:// 递给已运行的启动器并聚焦窗口；
                // 无法处理时页面文案仍可见，用户手动切回即可。
                return htmlWithLauncherRedirect(200,
                        "第三方登录成功，正在返回启动器…", "landing?status=completed");
            }
            if ("BIND_REQUIRED".equalsIgnoreCase(outcome)) {
                flow.put("status", "bind_required");
                if (qqFlow) {
                    flow.put("message", "请先在官网使用 QQ 登录并完成入服申请，再回到启动器登录。");
                    documents.save(FLOW_COLLECTION, flowId, flow);
                    return redirect("/login.html");
                }
                flow.put("claim_token", text(data, "bindingToken") == null ? text(data, "binding_token") : text(data, "bindingToken"));
                flow.put("message", "该第三方账号尚未绑定域账号，请先在站点完成绑定后重试");
                documents.save(FLOW_COLLECTION, flowId, flow);
                // 与站点网页端 BIND_REQUIRED 同一处理：带到登录页完成绑定。
                String bindingToken = flow.getOrDefault("claim_token", "").toString();
                return redirect(origin + "/login?externalLoginBindingToken="
                        + URLEncoder.encode(bindingToken, StandardCharsets.UTF_8)
                        + "&externalLoginProvider="
                        + URLEncoder.encode(String.valueOf(flow.getOrDefault("provider", "")), StandardCharsets.UTF_8)
                        + "&externalLoginType="
                        + URLEncoder.encode(String.valueOf(flow.getOrDefault("type", "")), StandardCharsets.UTF_8));
            }
            if ("BOUND".equalsIgnoreCase(outcome)) {
                flow.put("status", "error");
                flow.put("message", "绑定已完成，请回到启动器重新发起登录");
                documents.save(FLOW_COLLECTION, flowId, flow);
                return htmlWithLauncherRedirect(200,
                        "绑定已完成，请回到启动器重新发起第三方登录。", "landing?status=bound");
            }
            return failedLogin(flowId, flow);
        } catch (Exception error) {
            return failedLogin(flowId, flow);
        }
    }

    private boolean allowed(Map<String, Object> flow) {
        return !capabilities.qqOnly() || ("qq-oauth".equals(flow.get("provider")) && "oauth2".equals(flow.get("type")));
    }

    private Map<String, Object> activeFlow(String id) {
        if (id == null || !id.matches("[0-9a-f]{32}")) return null;
        Map<String, Object> flow = documents.findById(FLOW_COLLECTION, id).orElse(null);
        if (flow == null || !id.equals(flow.get("id")) || flow.get("provider") == null) return null;
        if (!expired(flow)) return flow;
        deleteFlow(id, flow);
        return null;
    }

    private static boolean expired(Map<String, Object> flow) {
        long created = MAPPER.valueToTree(flow.get("createdAt")).asLong(0L);
        return created <= 0L || System.currentTimeMillis() - created > FLOW_TTL_SECONDS * 1000L;
    }

    private void deleteFlow(String id, Map<String, Object> flow) {
        documents.delete(FLOW_COLLECTION, id);
        if (flow.get("state") != null) documents.delete(FLOW_COLLECTION, "state:" + flow.get("state"));
    }

    /** 关闭启动器后不会再有轮询。倒序分页回收无人领取的授权结果和索引。 */
    public void clearExpiredFlows() {
        try {
            int size = 100;
            int pages = (int) Math.ceilDiv(documents.count(FLOW_COLLECTION), size);
            for (int page = pages; page > 0; page--) {
                for (var item : documents.findAll(FLOW_COLLECTION, page, size)) {
                    if (item.get("id") instanceof String id && item.containsKey("createdAt") && expired(item)) {
                        deleteFlow(id, item);
                    }
                }
            }
        } catch (RuntimeException error) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "登录会话清理失败，将在下一轮重试");
        }
    }

    // 消费索引后再请求上游，重复回跳不能覆盖已经成功的结果。
    private synchronized Map<String, Object> pendingFlow(String state, boolean consume) {
        String key = "state:" + state;
        String id = documents.findById(FLOW_COLLECTION, key).map(doc -> (String) doc.get("flowId")).orElse(null);
        if (id == null) return null;
        Map<String, Object> flow = activeFlow(id);
        if (consume || flow == null) documents.delete(FLOW_COLLECTION, key);
        if (flow == null || !"pending".equals(flow.get("status"))) return null;
        return flow;
    }

    private PluginHttpResponse failedLogin(String id, Map<String, Object> flow) {
        String message = "授权未完成，请回到启动器重新登录。";
        documents.save(FLOW_COLLECTION, id, Map.of("id", id, "provider", flow.get("provider"),
                "type", flow.get("type"), "createdAt", flow.get("createdAt"), "status", "error", "message", message));
        return html(502, message);
    }

    private static PluginHttpResponse privateJson(Map<String, Object> body) {
        return new PluginHttpResponse(200, Map.of("Cache-Control", "no-store"), "application/json", body, false);
    }

    /**
     * 宿主 authorize 路由的 {type} 是必填路径段，空缺时取该提供方
     * supportedTypes 的第一项（与站点网页端按平台按钮传 type 等效）。
     * 不能拿 provider code 充当 type：code 不在 supportedTypes 里会被
     * 宿主以「该提供方未开放此登录方式」拒绝。
     */
    private String defaultType(String origin, String provider) throws Exception {
        JsonNode data = getJson(origin + "/api/external-login/providers");
        JsonNode list = data.path("data").isArray() ? data.get("data") : data.path("providers");
        if (list.isArray()) {
            for (JsonNode node : list) {
                String code = text(node, "code");
                if (code == null || code.isBlank()
                        || !code.trim().equalsIgnoreCase(provider.trim())) {
                    continue;
                }
                List<String> types = splitTypes(text(node, "supportedTypes"));
                if (types.isEmpty()) {
                    throw new IllegalStateException("该提供方未配置可用平台");
                }
                return types.getFirst();
            }
        }
        throw new IllegalStateException("第三方登录提供方不存在或未启用");
    }

    private static List<String> splitTypes(String supportedTypes) {
        List<String> types = new ArrayList<>();
        if (supportedTypes == null || supportedTypes.isBlank()) {
            return types;
        }
        for (String item : supportedTypes.split(",")) {
            if (!item.isBlank()) {
                types.add(item.trim());
            }
        }
        return types;
    }

    private static JsonNode getJson(String url) throws Exception {
        HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();
        HttpResponse<String> response = HTTP.send(httpRequest, HttpResponse.BodyHandlers.ofString());
        String body = response.body() == null ? "" : response.body();
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("HTTP " + response.statusCode());
        }
        return MAPPER.readTree(body);
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        return node.get(field).asText();
    }

    private static String segment(String path, int index) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String[] parts = path.split("/");
        return index < parts.length ? parts[index] : null;
    }

    private static String firstQuery(PluginHttpRequest request, String name) {
        List<String> values = request.query().get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static PluginHttpResponse badRequest(int status, String code, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", code);
        payload.put("message", message);
        return PluginHttpResponse.rawJson(status, payload);
    }

    private static PluginHttpResponse redirect(String location) {
        return new PluginHttpResponse(302, Map.of("Location", location, "Cache-Control", "no-store", "Referrer-Policy", "no-referrer"),
                "text/html; charset=utf-8", "", false);
    }

    /** 把回调携带的全部查询参数（code/state/type 及提供方附加项）原样重组。 */
    private static String queryString(PluginHttpRequest request) {
        StringBuilder qs = new StringBuilder();
        request.query().forEach((name, values) -> {
            if (values == null) {
                return;
            }
            for (String value : values) {
                if (qs.length() > 0) {
                    qs.append('&');
                }
                qs.append(URLEncoder.encode(name, StandardCharsets.UTF_8));
                if (value != null) {
                    qs.append('=').append(URLEncoder.encode(value, StandardCharsets.UTF_8));
                }
            }
        });
        return qs.isEmpty() ? "" : "?" + qs;
    }

    private static PluginHttpResponse html(int status, String message) {
        return htmlWithLauncherRedirect(status, message, null);
    }

    /** 结果页：正文之外尝试经 ymcl:// 深链把已运行的启动器拉回前台。自动跳转
     * 之外保留按钮兜底（部分浏览器拦截无用户手势的外部协议导航）；深链不可用时
     * 正文仍可见，不影响手动切回。 */
    private static PluginHttpResponse htmlWithLauncherRedirect(
            int status, String message, String deepLinkPath) {
        String escaped = message
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
        String script = "";
        String button = "";
        if (deepLinkPath != null) {
            String deepLink = "ymcl://auth/external/" + deepLinkPath;
            String escapedLink = deepLink.replace("'", "\\'");
            button = "<p style=\"margin:1.25rem 0 0\">"
                    + "<button onclick=\"location.replace('" + escapedLink + "')\" "
                    + "style=\"font:inherit;padding:.5rem 1.25rem;border:0;border-radius:.5rem;"
                    + "background:#34d399;color:#064e3b;cursor:pointer\">返回启动器</button></p>";
            script = "<script>setTimeout(function(){location.replace('"
                    + escapedLink + "')},600)</script>";
        }
        String html = "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>YMCL 第三方登录</title></head><body style=\"font-family:system-ui,sans-serif;"
                + "display:flex;min-height:100vh;align-items:center;justify-content:center;margin:0;"
                + "background:#0f172a;color:#e2e8f0\"><main style=\"max-width:28rem;padding:2rem;text-align:center\">"
                + "<h1 style=\"font-size:1.25rem;margin:0 0 1rem\">YMCL 启动器</h1>"
                + "<p style=\"margin:0;line-height:1.6\">" + escaped + "</p>" + button
                + "</main>" + script + "</body></html>";
        return new PluginHttpResponse(status, Map.of("Cache-Control", "no-store", "Referrer-Policy", "no-referrer"),
                "text/html; charset=utf-8", html, false);
    }
}
