package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Optional;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** 分发数据范围。限制独立持久化，解绑、删服或撤包不将历史资源解密为公开资源。 */
public final class YmclDistributionAccess {
    public static final String TEST_VIEW = "plugin:minecraft-server:test:view";
    public static final String TEST_DOWNLOAD = "plugin:minecraft-server:test:download";
    private static final String ACCESS = "ymcl_pack_access";
    /** 域身份开关：公开整合包的清单、mrpack 与自研文件是否只对已登录玩家开放（缺省开启）。 */
    public static final String LOGIN_REQUIRED_KEY = "pack_download_requires_login";
    private static final long TICKET_TTL_MILLIS = 15 * 60_000;
    private static final long TICKET_REUSE_MIN_MILLIS = 10 * 60_000;
    private record Grant(String packId, String version, long expiresAt, java.util.Set<String> hashes) {}
    private final java.util.concurrent.ConcurrentMap<String, Grant> grants = new java.util.concurrent.ConcurrentHashMap<>();
    /** 同一玩家反复检查更新时复用未过半的票据，避免每次检查都新增一张。 */
    private final java.util.concurrent.ConcurrentMap<String, String> issued = new java.util.concurrent.ConcurrentHashMap<>();
    private final PluginDocumentStore documents;
    private final Supplier<List<Object>> servers;
    private final java.time.Clock clock;

    public YmclDistributionAccess(PluginDocumentStore documents) {
        this(documents, List::of);
    }

    public YmclDistributionAccess(PluginDocumentStore documents, Supplier<List<Object>> servers) {
        this(documents, servers, java.time.Clock.systemUTC());
    }

    public YmclDistributionAccess(PluginDocumentStore documents, Supplier<List<Object>> servers, java.time.Clock clock) {
        this.documents = documents;
        this.servers = servers;
        this.clock = clock;
    }

    public List<Map<String, Object>> serverViews() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object source : servers.get()) append(result, source);
        return result;
    }

    private static void append(List<Map<String, Object>> result, Object value) {
        if (value instanceof List<?> list) list.forEach(item -> append(result, item));
        else if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(String.valueOf(key), item));
            result.add(copy);
        }
    }

    public boolean testServer(String id) {
        if (id == null || id.isBlank()) return false;
        return documents.findById("ymcl_bindings", id).map(row -> Boolean.TRUE.equals(row.get("testServer"))).orElse(false)
                || serverViews().stream().anyMatch(row -> id.equals(text(row.get("serverId")))
                        && Boolean.TRUE.equals(row.get("testServer")));
    }

    public boolean serverVisible(String id, PluginPrincipal principal) {
        return !testServer(id) || has(principal, TEST_VIEW);
    }

    public boolean packRestricted(String packId) {
        if (packId == null) return false;
        if (documents.findById(ACCESS, packId).isPresent()) return true;
        if (documents.findById("ymcl_packs", packId).map(row -> Boolean.TRUE.equals(row.get("testOnly"))).orElse(false)) return true;
        boolean restricted = bindings().stream().anyMatch(binding -> references(binding, packId)
                && testServer(text(binding.get("serverId"))));
        if (restricted) protect(packId);
        return restricted;
    }

    public boolean packVisible(String packId, PluginPrincipal principal) {
        return !packRestricted(packId) || has(principal, TEST_VIEW);
    }

    public boolean packDownloadable(String packId, PluginPrincipal principal) {
        if (packRestricted(packId)) return has(principal, TEST_VIEW) && has(principal, TEST_DOWNLOAD);
        return !loginRequired() || signedIn(principal);
    }

    /** 未登录且因登录要求（而非测试服限制）被拒：控制器据此返回 401 提示登录，而不是 404。 */
    public boolean needsLogin(String packId, PluginPrincipal principal) {
        return !signedIn(principal) && loginRequired() && !packRestricted(packId);
    }

    /** 自研 MOD 仅登录后可下载（问题 8 / Q1）。域身份可写 pack_download_requires_login=false 恢复匿名下载。 */
    public boolean loginRequired() {
        return documents.findById("ymcl_config", "domain")
                .map(config -> !Boolean.FALSE.equals(config.get(LOGIN_REQUIRED_KEY))).orElse(true);
    }

    public static boolean signedIn(PluginPrincipal principal) {
        return principal != null && principal.userId() != null;
    }

    /** 管理端预览和公开目录按同一绑定取版本。撤回的版本已从发布列表移除。 */
    public Optional<Map<String, Object>> releaseFor(Map<String, Object> binding) {
        String packId = text(binding.get("packId"));
        if (packId == null || packId.isBlank()) return Optional.empty();
        String pinned = text(binding.get("pinnedVersion"));
        String channel = binding.get("channel") == null ? "stable" : text(binding.get("channel"));
        Object versions = documents.findById("ymcl_packs", packId).map(pack -> pack.get("versions")).orElse(null);
        if (!(versions instanceof List<?> list)) return Optional.empty();
        return list.stream().filter(Map.class::isInstance).map(item -> (Map<?, ?>) item)
                .filter(item -> item.get("version") != null)
                .filter(item -> channel.equals(item.get("channel") == null ? "stable" : item.get("channel")))
                .filter(item -> pinned == null || pinned.isBlank() || pinned.equals(item.get("version")))
                .max(Comparator.comparingLong(item -> releasedAt(item.get("releasedAt"))))
                .flatMap(item -> documents.findById("ymcl_pack_versions", packId + "@" + item.get("version")))
                .filter(doc -> !Boolean.TRUE.equals(doc.get("yanked")) && releasedAt(doc.get("yanked")) == 0);
    }

    private static long releasedAt(Object value) {
        try { return Long.parseLong(String.valueOf(value)); }
        catch (NumberFormatException ignored) { return 0L; }
    }

    /** 保留旧版已经共享的绑定。新绑定使用独立包，防止单服发布时连带更新其他服。 */
    public void validatePrimaryPack(String serverId, String packId) {
        if (documents.findById("ymcl_bindings", serverId).filter(row -> packId.equals(row.get("packId"))).isPresent()) return;
        var owners = scan("ymcl_bindings").stream().filter(row -> packId.equals(row.get("packId")))
                .map(row -> row.get("serverId")).toList();
        if (!owners.isEmpty() && serverViews().stream().anyMatch(server -> owners.contains(server.get("serverId")))) {
            throw new IllegalArgumentException("该整合包已有绑定，请为此服务器发布独立整合包");
        }
    }

    /** 验证与保护在发布之前完成，MCP 与网页共用同一调用。 */
    public void preparePublication(String packId, Map<String, Object> binding, boolean testOnly) {
        String serverId = binding == null ? null : text(binding.get("serverId"));
        if (binding != null) {
            validateBinding(serverId, List.of(packId));
            if (!Boolean.TRUE.equals(binding.get("optional"))) validatePrimaryPack(serverId, packId);
            if (testOnly && !testServer(serverId)) throw new IllegalArgumentException("测试客户端不能绑定公开服务器");
        }
        if (testOnly || serverId != null && testServer(serverId) || packRestricted(packId)) {
            for (var row : bindings()) {
                if (references(row, packId) && !testServer(text(row.get("serverId")))) {
                    throw new IllegalArgumentException("整合包仍绑定公开服务器，请为测试服使用独立 packId");
                }
            }
            protect(packId);
        }
    }

    public void validateBinding(String serverId, List<String> packIds) {
        if (serverId == null || serverId.isBlank()) throw new IllegalArgumentException("serverId is required");
        boolean test = testServer(serverId);
        if (!test && packIds.stream().anyMatch(this::packRestricted)) {
            throw new IllegalArgumentException("测试客户端不能绑定公开服务器");
        }
        if (test) {
            for (String packId : packIds) {
                for (var row : bindings()) {
                    if (references(row, packId) && !testServer(text(row.get("serverId")))) {
                        throw new IllegalArgumentException("整合包仍绑定公开服务器，请为测试服使用独立 packId");
                    }
                }
            }
        }
    }

    public void sealBinding(Map<String, Object> binding) {
        String id = text(binding.get("serverId"));
        boolean test = testServer(id);
        binding.put("testServer", test);
        if (test) {
            for (String key : List.of("packId", "optionalPackId")) {
                String packId = text(binding.get(key));
                if (packId != null && !packId.isBlank()) protect(packId);
            }
        }
    }

    public void protect(String packId) {
        documents.save(ACCESS, packId, Map.of("packId", packId, "testOnly", true));
    }

    /** CAS 地址没有 packId：按实际版本引用授权，共享公开内容保持可用，孤立对象不公开。 */
    public boolean objectDownloadable(String hash, PluginPrincipal principal) {
        if (objectAnonymous(hash)) return true;
        if (objectPublic(hash) && signedIn(principal)) return true;
        return has(principal, TEST_VIEW) && has(principal, TEST_DOWNLOAD)
                && scan("ymcl_pack_versions").stream().anyMatch(row -> containsHash(row, hash));
    }

    /** 不登录也能下载：镜像的第三方资源，或关闭登录要求时公开整合包里的文件。 */
    public boolean objectAnonymous(String hash) {
        if (!documents.findByField("ymcl_mirrors", "sha512", hash, 1, 1).isEmpty()) return true;
        return !loginRequired() && objectPublic(hash);
    }

    public boolean objectPublic(String hash) {
        if (!documents.findByField("ymcl_mirrors", "sha512", hash, 1, 1).isEmpty()) return true;
        return scan("ymcl_pack_versions").stream().anyMatch(row -> containsHash(row, hash)
                && !packRestricted(text(row.get("packId"))));
    }

    private static boolean containsHash(Map<String, Object> version, String hash) {
        if (!(version.get("manifest") instanceof Map<?, ?> manifest)
                || !(manifest.get("files") instanceof List<?> files)) return false;
        return files.stream().anyMatch(file -> file instanceof Map<?, ?> entry && hash.equals(entry.get("sha512")));
    }

    /** 启动器的并发下载器不携带域会话；签发 15 分钟、单版本和摘要集合范围的随机授权。 */
    public String objectTicket(String packId, String version, PluginPrincipal principal) {
        boolean restricted = packRestricted(packId);
        if (!restricted && (!loginRequired() || !signedIn(principal))) return null;
        if (!packDownloadable(packId, principal)) throw new IllegalArgumentException("没有测试客户端下载权限");
        long now = clock.millis();
        grants.entrySet().removeIf(entry -> entry.getValue().expiresAt() <= now);
        issued.values().removeIf(ticket -> !grants.containsKey(ticket));
        String owner = principal.userId() + "\n" + packId + "\n" + version;
        String previous = issued.get(owner);
        Grant reusable = previous == null ? null : grants.get(previous);
        if (reusable != null && reusable.expiresAt() - now >= TICKET_REUSE_MIN_MILLIS) return previous;
        if (grants.size() >= 16384) throw new IllegalStateException("下载授权过多，请稍后重试");
        var doc = documents.findById("ymcl_pack_versions", packId + "@" + version).orElseThrow();
        java.util.Set<String> hashes = new java.util.HashSet<>();
        if (doc.get("manifest") instanceof Map<?, ?> manifest && manifest.get("files") instanceof List<?> files) {
            for (Object file : files) if (file instanceof Map<?, ?> row && row.get("sha512") instanceof String hash) hashes.add(hash);
        }
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        String ticket = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        grants.put(ticket, new Grant(packId, version, now + TICKET_TTL_MILLIS, java.util.Set.copyOf(hashes)));
        issued.put(owner, ticket);
        return ticket;
    }

    public boolean ticketAllows(String ticket, String hash) {
        if (ticket == null || ticket.length() != 43) return false;
        Grant grant = grants.get(ticket);
        if (grant == null) return false;
        if (grant.expiresAt() <= clock.millis()) { grants.remove(ticket); return false; }
        return grant.hashes().contains(hash) && documents.findById("ymcl_pack_versions", grant.packId() + "@" + grant.version())
                .map(row -> containsHash(row, hash)).orElse(false);
    }

    public boolean eventVisible(Object envelope, PluginPrincipal principal) {
        if (!(envelope instanceof Map<?, ?> event) || !(event.get("payload") instanceof Map<?, ?> data)) return true;
        String packId = text(data.get("packId"));
        String serverId = text(data.get("serverId"));
        return (packId == null || packVisible(packId, principal))
                && (serverId == null || serverVisible(serverId, principal));
    }

    private static boolean references(Map<String, Object> binding, String packId) {
        return packId.equals(binding.get("packId")) || packId.equals(binding.get("optionalPackId"))
                || binding.get("packIds") instanceof List<?> ids && ids.contains(packId);
    }

    private List<Map<String, Object>> bindings() {
        List<Map<String, Object>> result = new ArrayList<>(scan("ymcl_bindings"));
        result.addAll(serverViews());
        return result;
    }

    public List<Map<String, Object>> scan(String collection) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int page = 1; ; page++) {
            var batch = documents.findAll(collection, page, 200);
            result.addAll(batch);
            if (batch.size() < 200) return result;
        }
    }

    private static boolean has(PluginPrincipal principal, String permission) {
        return principal != null && principal.userId() != null && principal.hasPermission(permission);
    }

    private static String text(Object value) { return value == null ? null : String.valueOf(value); }
}
