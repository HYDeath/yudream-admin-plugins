package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.ymcl.interfaces.support.PathSegments;
import online.yudream.base.plugin.skin.api.PluginSkinClosetItem;
import online.yudream.base.plugin.skin.api.PluginSkinProfile;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.skin.api.PluginSkinTexture;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 皮肤衣柜端点的实际实现。本类是整个适配器里唯一允许 import skin.api 的地方：
 * 皮肤站插件缺席时，本类加载即抛 {@link LinkageError}，由
 * {@link YmclSkinWardrobeController} 的边界 catch 转为 501 降级。
 * 因此 skin 类型绝不能上溯到控制器的任何签名（注册期 getDeclaredMethods 会
 * 在皮肤站缺席的宿主上炸掉整个 onEnable——这正是旧版把 skin/api shade 进
 * 本 JAR 的原因；类隔离后不再需要打包 Provider API）。
 *
 * 字段名与启动器侧 serde 结构（YmclCloset 等）逐字一致（snake_case）。
 */
final class YmclSkinWardrobeHandlers {

    private static final String SKIN_PLUGIN_CODE = "yudream-skin";
    /** 皮肤站匿名纹理直出端点（与 authlib-injector 的 textureBaseUrl 一致）。 */
    private static final String TEXTURE_BASE_PATH = "/api/plugins/yudream-skin/textures/";

    private YmclSkinWardrobeHandlers() {
    }

    // ------------------------------------------------------------------
    // GET /v1/skins/profiles — 当前域用户名下的 Minecraft 档案
    // ------------------------------------------------------------------
    static PluginHttpResponse profiles(PluginContext context, PluginHttpRequest request) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        List<PluginSkinProfile> profiles = skin.get().findProfilesByOwner(String.valueOf(userId));
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (int index = 0; index < profiles.size(); index++) {
            PluginSkinProfile profile = profiles.get(index);
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", profile.uuid());
            node.put("name", profile.name());
            // SPI 不知道当前会话绑定哪个档案；单档案直接标 current，多档案由
            // 启动器让用户选择。
            node.put("current", index == 0);
            nodes.add(node);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("profiles", nodes);
        return PluginHttpResponse.rawJson(200, body);
    }

    // ------------------------------------------------------------------
    // POST /v1/skins/profiles — 创建当前用户的 Minecraft 角色
    // ------------------------------------------------------------------
    static PluginHttpResponse createProfile(PluginContext context, PluginHttpRequest request) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        Map<String, Object> body;
        try {
            body = readJson(request.body());
        } catch (Exception error) {
            return badRequest(400, "invalid_body", "Request body must be JSON");
        }
        String name = textOrNull(body.get("name"));
        if (name == null || name.isBlank()) {
            return badRequest(400, "invalid_body", "name is required");
        }
        PluginSkinProfile profile;
        try {
            profile = skin.get().createPlayerForOwner(String.valueOf(userId), name.trim());
        } catch (IllegalArgumentException error) {
            return badRequest(400, "invalid_name", String.valueOf(error.getMessage()));
        }
        Map<String, Object> node = profileNode(profile);
        node.put("current", true);
        return PluginHttpResponse.rawJson(200, Map.of("profile", node));
    }

    // ------------------------------------------------------------------
    // GET /v1/skins/closet/{profileId} — 档案衣柜
    // ------------------------------------------------------------------
    static PluginHttpResponse closet(PluginContext context, PluginHttpRequest request,
            YmclCapabilitiesController capabilities) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        String owner = String.valueOf(userId);
        PluginSkinProfile profile = ownedProfile(skin.get(), owner, PathSegments.segment(request.path(), 3));
        if (profile == null) {
            return forbidden();
        }
        String origin = origin(capabilities, request);
        List<PluginSkinClosetItem> items = skin.get().findClosetByOwner(owner);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("profile", profileNode(profile));
        body.put("equipped", equippedNode(origin, items, profile));
        body.put("skins", closetNodes(origin, skin.get(), owner, items, false));
        body.put("capes", closetNodes(origin, skin.get(), owner, items, true));
        return PluginHttpResponse.rawJson(200, body);
    }

    // ------------------------------------------------------------------
    // POST /v1/skins/closet/{profileId}/equip — 一键换装（null = 卸下）
    // ------------------------------------------------------------------
    static PluginHttpResponse equip(PluginContext context, PluginHttpRequest request,
            YmclCapabilitiesController capabilities) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        String owner = String.valueOf(userId);
        PluginSkinProfile profile = ownedProfile(skin.get(), owner, PathSegments.segment(request.path(), 3));
        if (profile == null) {
            return forbidden();
        }
        Map<String, Object> body;
        try {
            body = readJson(request.body());
        } catch (Exception error) {
            return badRequest(400, "invalid_body", "Request body must be JSON");
        }
        List<PluginSkinClosetItem> items = skin.get().findClosetByOwner(owner);
        // 没给的字段、以及与正在穿的相同的 id 都表示这一件不变：不检查是否在衣柜里，也不改动它
        // （正在穿的可能是正版皮肤，或已从衣柜移除的材质，衣柜端点给的是 hash:… 形式的 id）。
        String skinId = textOrNull(body.get("skin_id"));
        String capeId = textOrNull(body.get("cape_id"));
        boolean changeSkin = body.containsKey("skin_id") && !isWorn(items, skinId, profile.skin());
        boolean changeCape = body.containsKey("cape_id") && !isWorn(items, capeId, profile.cape());
        String skinHash = changeSkin ? resolveItemHash(items, skinId, false) : null;
        String capeHash = changeCape ? resolveItemHash(items, capeId, true) : null;
        if (changeSkin && skinId != null && skinHash == null) {
            return badRequest(400, "unknown_skin", "衣柜里没有这件皮肤，请刷新后再试");
        }
        if (changeCape && capeId != null && capeHash == null) {
            return badRequest(400, "unknown_cape", "衣柜里没有这件披风，请刷新后再试");
        }
        try {
            if (changeSkin) {
                wear(skin.get(), profile, "skin", skinHash);
            }
            if (changeCape) {
                wear(skin.get(), profile, "cape", capeHash);
            }
        } catch (IllegalArgumentException error) {
            return badRequest(400, "invalid_request", String.valueOf(error.getMessage()));
        }
        PluginSkinProfile updated = skin.get().findProfileByUuid(profile.uuid()).orElse(profile);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("equipped", equippedNode(origin(capabilities, request),
                skin.get().findClosetByOwner(owner), updated));
        return PluginHttpResponse.rawJson(200, payload);
    }

    // ------------------------------------------------------------------
    // POST /v1/skins/closet/{profileId}/skins — 上传皮肤入库（不自动装备）
    // ------------------------------------------------------------------
    static PluginHttpResponse upload(PluginContext context, PluginHttpRequest request,
            YmclCapabilitiesController capabilities) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        Map<String, Object> body;
        try {
            body = readJson(request.body());
        } catch (Exception error) {
            return badRequest(400, "invalid_body", "Request body must be JSON");
        }
        String data = textOrNull(body.get("data"));
        if (data == null || data.isBlank()) {
            return badRequest(400, "invalid_body", "请选择要上传的 PNG 文件（data 字段为空）");
        }
        String name = textOrNull(body.get("name"));
        // 启动器发 "classic"|"slim"，皮肤站 SkinTextureType.from 两者都认。
        String model = "slim".equalsIgnoreCase(textOrNull(body.get("model"))) ? "slim" : "classic";
        PluginSkinClosetItem item;
        try {
            item = skin.get().uploadClosetSkin(String.valueOf(userId), name, model, data,
                    Boolean.TRUE.equals(body.get("public")));
        } catch (IllegalArgumentException error) {
            return badRequest(400, "invalid_skin", String.valueOf(error.getMessage()));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("skin", skinNode(origin(capabilities, request), item,
                skin.get().findTextureFor(String.valueOf(userId), item.textureHash()).orElse(null)));
        return PluginHttpResponse.rawJson(200, payload);
    }

    // ------------------------------------------------------------------
    // POST /v1/skins/closet/{profileId}/capes — 上传披风入库（不自动装备）
    // ------------------------------------------------------------------
    static PluginHttpResponse uploadCape(PluginContext context, PluginHttpRequest request,
            YmclCapabilitiesController capabilities) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        Map<String, Object> body;
        try {
            body = readJson(request.body());
        } catch (Exception error) {
            return badRequest(400, "invalid_body", "Request body must be JSON");
        }
        String data = textOrNull(body.get("data"));
        if (data == null || data.isBlank()) {
            return badRequest(400, "invalid_body", "请选择要上传的 PNG 文件（data 字段为空）");
        }
        String name = textOrNull(body.get("name"));
        PluginSkinClosetItem item;
        try {
            item = skin.get().uploadClosetCape(String.valueOf(userId), name, data,
                    Boolean.TRUE.equals(body.get("public")));
        } catch (IllegalArgumentException error) {
            return badRequest(400, "invalid_cape", String.valueOf(error.getMessage()));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cape", skinNode(origin(capabilities, request), item,
                skin.get().findTextureFor(String.valueOf(userId), item.textureHash()).orElse(null)));
        return PluginHttpResponse.rawJson(200, payload);
    }

    // ------------------------------------------------------------------
    // GET /v1/skins/library?page&limit&q&type&sort — 公共皮肤库（只含公开上传，与官网一致）
    // ------------------------------------------------------------------
    static PluginHttpResponse library(PluginContext context, PluginHttpRequest request,
            YmclCapabilitiesController capabilities) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        int page = Math.min(positiveIntOrDefault(request.query().get("page"), 1), MAX_PAGE);
        int limit = Math.min(positiveIntOrDefault(request.query().get("limit"), 24), 48);
        String type = first(request, "type").toLowerCase(Locale.ROOT);
        if (!type.isEmpty() && !"all".equals(type) && !"skin".equals(type) && !"cape".equals(type)) {
            return badRequest(400, "invalid_type", "type 只能是 skin 或 cape");
        }
        String sort = first(request, "sort").toLowerCase(Locale.ROOT);
        if (!sort.isEmpty() && !"new".equals(sort) && !"hot".equals(sort)) {
            return badRequest(400, "invalid_sort", "sort 只能是 new 或 hot");
        }
        Map<String, Object> result = skin.get().gallery(String.valueOf(userId), first(request, "q"),
                type.isEmpty() ? "all" : type, sort.isEmpty() ? "new" : sort, page, limit);
        String origin = origin(capabilities, request);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Object record : result.get("records") instanceof List<?> records ? records : List.of()) {
            Map<?, ?> row = (Map<?, ?>) record;
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", row.get("hash"));
            putTexture(node, origin, row);
            node.put("public", true);
            node.put("uploader", row.get("uploader"));
            node.put("uses", row.get("uses"));
            node.put("mine", Boolean.TRUE.equals(row.get("mine")));
            items.add(node);
        }
        long total = result.get("total") instanceof Number number ? number.longValue() : 0;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("page", page);
        body.put("has_more", (long) page * limit < total);
        body.put("items", items);
        return PluginHttpResponse.rawJson(200, body);
    }

    // ------------------------------------------------------------------
    // GET /v1/skins/uploads — 我上传的材质，最新在前
    // PATCH /v1/skins/uploads/{hash} — 改名 / 改公开
    // DELETE /v1/skins/uploads/{hash} — 删除（别人在用时改为下架）
    // ------------------------------------------------------------------
    static PluginHttpResponse uploads(PluginContext context, PluginHttpRequest request,
            YmclCapabilitiesController capabilities) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        String origin = origin(capabilities, request);
        return PluginHttpResponse.rawJson(200, Map.of("items", skin.get().myUploads(String.valueOf(userId)).stream()
                .map(row -> uploadNode(origin, row)).toList()));
    }

    static PluginHttpResponse updateUpload(PluginContext context, PluginHttpRequest request,
            YmclCapabilitiesController capabilities) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        String owner = String.valueOf(userId);
        Map<String, Object> current = ownUpload(skin.get(), owner, PathSegments.segment(request.path(), 3));
        if (current == null) {
            return notOwnUpload();
        }
        Map<String, Object> body;
        try {
            body = readJson(request.body());
        } catch (Exception error) {
            return badRequest(400, "invalid_body", "请求体必须是 JSON，例如 {\"name\":\"新名字\",\"public\":true}");
        }
        // 没给的字段保持不变
        Object name = body.containsKey("name") ? body.get("name") : current.get("name");
        Object open = body.containsKey("public") ? body.get("public") : current.get("publicAccess");
        if (!(name instanceof String text) || text.isBlank()) {
            return badRequest(400, "invalid_name", "名称不能为空");
        }
        if (!(open instanceof Boolean publicAccess)) {
            return badRequest(400, "invalid_body", "public 只能是 true 或 false");
        }
        try {
            return PluginHttpResponse.rawJson(200, Map.of("texture", uploadNode(origin(capabilities, request),
                    skin.get().updateMyUpload(owner, String.valueOf(current.get("hash")), text.trim(), publicAccess))));
        } catch (IllegalArgumentException error) {
            return badRequest(400, "invalid_name", String.valueOf(error.getMessage()));
        }
    }

    static PluginHttpResponse deleteUpload(PluginContext context, PluginHttpRequest request) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        String owner = String.valueOf(userId);
        Map<String, Object> current = ownUpload(skin.get(), owner, PathSegments.segment(request.path(), 3));
        if (current == null) {
            return notOwnUpload();
        }
        Map<String, Object> result;
        try {
            result = skin.get().deleteMyUpload(owner, String.valueOf(current.get("hash")));
        } catch (IllegalArgumentException error) {
            return notOwnUpload();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deleted", Boolean.TRUE.equals(result.get("deleted")));
        body.put("unpublished", Boolean.TRUE.equals(result.get("unpublished")));
        return PluginHttpResponse.rawJson(200, body);
    }

    /** 能力清单的 skins 节点；皮肤站版本较旧时为空，启动器按旧接口使用。 */
    static Map<String, Object> capabilityNode(PluginContext context) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return Map.of();
        }
        boolean publicUpload = skin.get().publicUploadEnabled();
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("features", List.of("visibility", "uploads", "library_search"));
        node.put("public_upload", publicUpload);
        return node;
    }

    private static Map<String, Object> ownUpload(PluginSkinService skin, String owner, String hash) {
        return skin.myUploads(owner).stream().filter(row -> hash != null && hash.equals(row.get("hash")))
                .findFirst().orElse(null);
    }

    /** 不存在与不是自己的同一回答，不透露别人是否上传过该文件。 */
    private static PluginHttpResponse notOwnUpload() {
        return badRequest(404, "not_found", "你的上传里没有这个材质");
    }

    private static Map<String, Object> uploadNode(String origin, Map<String, Object> row) {
        Map<String, Object> node = new LinkedHashMap<>();
        putTexture(node, origin, row);
        node.put("public", Boolean.TRUE.equals(row.get("publicAccess")));
        node.put("uses", row.get("uses"));
        // 宿主把 Long 写成 JSON 字符串，启动器按数字读取：用 BigInteger 保持数字
        node.put("uploaded_at", row.get("uploadedAt") instanceof Number time
                ? java.math.BigInteger.valueOf(time.longValue()) : null);
        return node;
    }

    private static void putTexture(Map<String, Object> node, String origin, Map<?, ?> row) {
        node.put("hash", row.get("hash"));
        node.put("name", row.get("name"));
        node.put("type", "cape".equalsIgnoreCase(textOrNull(row.get("type"))) ? "cape" : "skin");
        node.put("variant", variantOf(textOrNull(row.get("model"))));
        node.put("url", origin + TEXTURE_BASE_PATH + row.get("hash"));
    }

    /** 防止超大页码在分页计算时溢出。 */
    private static final int MAX_PAGE = 1_000_000;

    private static String first(PluginHttpRequest request, String key) {
        List<String> values = request.query().get(key);
        return values == null || values.isEmpty() || values.get(0) == null ? "" : values.get(0).trim();
    }

    // ------------------------------------------------------------------
    // POST /v1/skins/closet/{profileId}/collect — 公共皮肤收入衣柜
    // ------------------------------------------------------------------
    static PluginHttpResponse collect(PluginContext context, PluginHttpRequest request,
            YmclCapabilitiesController capabilities) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        Map<String, Object> body;
        try {
            body = readJson(request.body());
        } catch (Exception error) {
            return badRequest(400, "invalid_body", "Request body must be JSON");
        }
        String hash = textOrNull(body.get("hash"));
        if (hash == null || hash.isBlank()) {
            return badRequest(400, "invalid_body", "hash is required");
        }
        PluginSkinClosetItem item;
        try {
            item = skin.get().collectTextureToCloset(
                    String.valueOf(userId), hash, textOrNull(body.get("name")));
        } catch (IllegalArgumentException error) {
            return badRequest(400, "invalid_texture", String.valueOf(error.getMessage()));
        }
        String origin = origin(capabilities, request);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("skin", skinNode(origin, item,
                skin.get().findTextureFor(String.valueOf(userId), item.textureHash()).orElse(null)));
        return PluginHttpResponse.rawJson(200, payload);
    }

    // ------------------------------------------------------------------
    // DELETE /v1/skins/closet/{profileId}/skins/{skinId} — 删除衣柜皮肤
    // ------------------------------------------------------------------
    static PluginHttpResponse delete(PluginContext context, PluginHttpRequest request) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        String skinId = PathSegments.segment(request.path(), 5);
        if (skinId == null || skinId.isBlank()) {
            return badRequest(400, "invalid_path", "skinId is required");
        }
        try {
            skin.get().removeClosetSkin(String.valueOf(userId), skinId);
        } catch (IllegalArgumentException error) {
            // 衣柜项不存在 / 不是自己的衣柜 —— 对启动器同为不可操作。
            return badRequest(403, "forbidden", String.valueOf(error.getMessage()));
        }
        return PluginHttpResponse.rawJson(200, Map.of());
    }

    // ------------------------------------------------------------------
    // PATCH /v1/skins/closet/{profileId}/skins/{skinId}
    // PATCH /v1/skins/closet/{profileId}/capes/{capeId} — 衣柜条目改名
    //（与官网衣柜同一存储；名称去首尾空白后 1–32 字）
    // ------------------------------------------------------------------
    static final int CLOSET_NAME_MAX = 32;

    static PluginHttpResponse rename(PluginContext context, PluginHttpRequest request,
            YmclCapabilitiesController capabilities, boolean cape) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        String owner = String.valueOf(userId);
        PluginSkinProfile profile = ownedProfile(skin.get(), owner, PathSegments.segment(request.path(), 3));
        if (profile == null) {
            return forbidden();
        }
        String itemId = PathSegments.segment(request.path(), 5);
        if (itemId == null || itemId.isBlank()) {
            return badRequest(400, "invalid_path", cape ? "缺少披风 id" : "缺少皮肤 id");
        }
        Map<String, Object> body;
        try {
            body = request.body() == null || request.body().isBlank() ? Map.of() : readJson(request.body());
        } catch (Exception error) {
            return badRequest(400, "invalid_body", "请求体必须是 JSON，例如 {\"name\":\"新名字\"}");
        }
        Object raw = body.get("name");
        String name = raw instanceof String text ? text.trim() : "";
        if (name.isEmpty()) {
            return badRequest(400, "invalid_name", "名称不能为空");
        }
        if (name.codePointCount(0, name.length()) > CLOSET_NAME_MAX) {
            return badRequest(400, "invalid_name", "名称最多 " + CLOSET_NAME_MAX + " 个字");
        }
        List<PluginSkinClosetItem> items = skin.get().findClosetByOwner(owner);
        PluginSkinClosetItem item = items.stream().filter(it -> itemId.equals(it.id())).findFirst().orElse(null);
        PluginSkinTexture texture = item == null ? null
                : skin.get().findTextureFor(owner, item.textureHash()).orElse(null);
        boolean isCape = texture != null && "cape".equalsIgnoreCase(textOrNull(texture.type()));
        if (item == null || isCape != cape) {
            return badRequest(404, "not_found", cape ? "衣柜里没有这件披风" : "衣柜里没有这件皮肤");
        }
        PluginSkinClosetItem renamed;
        try {
            renamed = skin.get().renameClosetItem(owner, itemId, name);
        } catch (UnsupportedOperationException | AbstractMethodError error) {
            return badRequest(501, "skins_unavailable", "皮肤站版本过旧，暂不支持改名");
        } catch (IllegalArgumentException error) {
            return badRequest(400, "invalid_name", String.valueOf(error.getMessage()));
        }
        return PluginHttpResponse.rawJson(200, Map.of(cape ? "cape" : "skin",
                skinNode(origin(capabilities, request), renamed, texture)));
    }

    // ------------------------------------------------------------------
    // POST /v1/skins/official-bind — 启动器推送式正版绑定/会话续推
    //（启动器用已入列 Azure 应用完成 Microsoft 链路，站点只验证与落库；
    //  owner 一律取会话 principal，绝不信 payload 里的用户标识）
    // ------------------------------------------------------------------
    static PluginHttpResponse bindOfficial(PluginContext context, PluginHttpRequest request) {
        Optional<PluginSkinService> skin = skinService(context);
        if (skin.isEmpty()) {
            return unavailable();
        }
        Long userId = principalUserId(request);
        if (userId == null) {
            return unauthorized();
        }
        Map<String, Object> body;
        try {
            body = readJson(request.body());
        } catch (Exception error) {
            return badRequest(400, "invalid_body", "Request body must be JSON");
        }
        String accessToken = textOrNull(body.get("access_token"));
        if (accessToken == null || accessToken.isBlank()) {
            return badRequest(400, "invalid_body", "access_token is required");
        }
        Long expiresAt = body.get("expires_at") instanceof Number number ? number.longValue() : null;
        try {
            Map<String, Object> result =
                    skin.get().bindOfficialFromLauncher(String.valueOf(userId), accessToken, expiresAt);
            return PluginHttpResponse.rawJson(200, result);
        } catch (IllegalArgumentException error) {
            return badRequest(400, "official_bind_rejected", String.valueOf(error.getMessage()));
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** 皮肤站插件可能未安装/未启用（LinkageError = 类不可达），一律降级。 */
    private static Optional<PluginSkinService> skinService(PluginContext context) {
        try {
            return context.service(SKIN_PLUGIN_CODE, PluginSkinService.class);
        } catch (LinkageError error) {
            return Optional.empty();
        }
    }

    private static PluginHttpResponse unavailable() {
        return badRequest(501, "skins_unavailable", "该域未启用皮肤站服务");
    }

    private static Long principalUserId(PluginHttpRequest request) {
        var principal = request.principal();
        return principal == null ? null : principal.userId();
    }

    private static PluginHttpResponse unauthorized() {
        return badRequest(401, "unauthenticated", "Sign in to this domain to use the wardrobe");
    }

    private static PluginHttpResponse forbidden() {
        return badRequest(403, "forbidden", "不是该档案的拥有者");
    }

    private static PluginHttpResponse badRequest(int status, String code, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", code);
        payload.put("message", message);
        return PluginHttpResponse.rawJson(status, payload);
    }

    private static Map<String, Object> readJson(String body) throws Exception {
        return new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(body, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                });
    }

    private static String textOrNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }

    private static int positiveIntOrDefault(List<String> values, int fallback) {
        if (values == null || values.isEmpty()) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(values.get(0).trim());
            return Math.max(value, 1);
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    /** 纹理等绝对 URL 的基址：与 capabilities 同源（APP_WEB_URL 优先）。 */
    private static String origin(YmclCapabilitiesController capabilities, PluginHttpRequest request) {
        return capabilities.resolveEffectiveOrigin(request);
    }

    private static PluginSkinProfile ownedProfile(PluginSkinService skin, String owner, String profileId) {
        if (profileId == null || profileId.isBlank()) {
            return null;
        }
        return skin.findProfileByUuid(profileId)
                .filter(profile -> owner.equals(profile.ownerId()))
                .orElse(null);
    }

    /** 请求的 id 就是正在显示的那件（都为 null = 本来就没穿）。 */
    private static boolean isWorn(List<PluginSkinClosetItem> items, String itemId, PluginSkinTexture worn) {
        if (itemId == null || worn == null) {
            return itemId == null && worn == null;
        }
        return itemId.equals(itemIdForHash(items, worn.hash())) || itemId.equals("hash:" + worn.hash());
    }

    private static void wear(PluginSkinService skin, PluginSkinProfile profile, String type, String hash) {
        if (hash != null) {
            skin.setProfileTexture(profile.uuid(), type, hash);
        } else {
            skin.clearProfileTexture(profile.uuid(), type);
        }
    }

    /** 衣柜条目 id（userId:hash）→ 同类材质的 hash；null 透传（表示卸下）。 */
    private static String resolveItemHash(List<PluginSkinClosetItem> items, String itemId, boolean cape) {
        if (itemId == null) {
            return null;
        }
        return items.stream()
                .filter(item -> itemId.equals(item.id()) && "cape".equalsIgnoreCase(item.textureType()) == cape)
                .map(PluginSkinClosetItem::textureHash)
                .findFirst()
                .orElse(null);
    }

    /** 已装备纹理反查衣柜条目 id；不在衣柜（历史外置纹理）时给合成 id。 */
    private static String itemIdForHash(List<PluginSkinClosetItem> items, String hash) {
        return items.stream()
                .filter(item -> hash != null && hash.equals(item.textureHash()))
                .map(PluginSkinClosetItem::id)
                .findFirst()
                .orElse("hash:" + hash);
    }

    private static Map<String, Object> profileNode(PluginSkinProfile profile) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", profile.uuid());
        node.put("name", profile.name());
        return node;
    }

    private static Map<String, Object> equippedNode(String origin, List<PluginSkinClosetItem> items,
            PluginSkinProfile profile) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("skin", profile.skin() == null ? null : skinNode(origin,
                items.stream().filter(item -> item.textureHash().equals(profile.skin().hash())).findFirst()
                        .orElse(null),
                profile.skin()));
        node.put("cape_id", profile.cape() == null ? null : itemIdForHash(items, profile.cape().hash()));
        return node;
    }

    /** 衣柜按 skin/cape 分流：逐条查纹理 type（"skin" | "cape"）。 */
    private static List<Map<String, Object>> closetNodes(String origin, PluginSkinService skin,
            String owner, List<PluginSkinClosetItem> items, boolean capes) {
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (PluginSkinClosetItem item : items) {
            PluginSkinTexture texture = skin.findTextureFor(owner, item.textureHash()).orElse(null);
            boolean isCape = texture != null && "cape".equalsIgnoreCase(textOrNull(texture.type()));
            if (isCape != capes) {
                continue;
            }
            nodes.add(skinNode(origin, item, texture));
        }
        return nodes;
    }

    private static Map<String, Object> skinNode(String origin, PluginSkinClosetItem item,
            PluginSkinTexture texture) {
        String hash = texture != null ? texture.hash()
                : (item != null ? item.textureHash() : null);
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", item != null ? item.id() : "hash:" + hash);
        node.put("name", item != null && item.itemName() != null ? item.itemName()
                : (texture != null ? texture.name() : null));
        node.put("variant", texture == null ? "UNKNOWN" : variantOf(texture.model()));
        node.put("url", origin + TEXTURE_BASE_PATH + hash);
        node.put("hash", hash);
        node.put("public", texture != null && Boolean.TRUE.equals(texture.publicAccess()));
        return node;
    }

    /** 皮肤站 model 值（default/slim/alex…）→ YAP variant（CLASSIC/SLIM/UNKNOWN）。 */
    private static String variantOf(String model) {
        if (model == null) {
            return "UNKNOWN";
        }
        String normalized = model.trim().toLowerCase(Locale.ROOT);
        if ("slim".equals(normalized) || "alex".equals(normalized)) {
            return "SLIM";
        }
        if ("default".equals(normalized) || "classic".equals(normalized) || "steve".equals(normalized)) {
            return "CLASSIC";
        }
        return "UNKNOWN";
    }
}
