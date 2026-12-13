package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.ymcl.api.YmclPackCatalogService;
import online.yudream.base.plugin.ymcl.api.YmclContributionProvider;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MIP 整合包目录聚合（YmclPackCatalogService 实现）：
 * 依据服务器绑定的渠道和固定版本选择整合包
 * （必装绑定 packId 才进目录；optionalPackId 增强包不进）。
 * 整包 sha512 现场从归档计算并缓存于版本文档（archiveSha512）。
 */
public class YmclPackCatalogServiceImpl implements YmclPackCatalogService {

    private static final String PACKS = "ymcl_packs";
    private static final String VERSIONS = "ymcl_pack_versions";
    private static final String BINDINGS = "ymcl_bindings";

    private final YmclDistributionAccess access;
    private final PluginContext context;
    private final PluginDocumentStore documents;
    private final PluginFileStore files;

    public YmclPackCatalogServiceImpl(PluginContext context, PluginDocumentStore documents,
                                      PluginFileStore files) {
        this.access = new YmclDistributionAccess(documents, () -> new YmclContributionAggregator(context).serverBindings());
        this.context = context;
        this.documents = documents;
        this.files = files;
    }

    @Override
    public List<Map<String, Object>> catalog() {
        List<Map<String, Object>> catalog = new ArrayList<>();
        for (Map<String, Object> binding : access.scan(BINDINGS)) {
            String packId = text(binding.get("packId"));
            String serverId = text(binding.get("serverId"));
            if (packId == null || serverId == null || access.packRestricted(packId) || !access.serverVisible(serverId, null)) {
                continue;
            }
            Map<String, Object> version = access.releaseFor(binding).orElse(null);
            if (version == null) {
                continue;
            }
            Map<String, Object> server = bindingServerView(serverId);
            if (server == null) {
                // 绑定的服务器已关闭/删除：条目整体不进目录（mc-interop 导入与启动器 /v1/data 同源生效）
                continue;
            }
            catalog.add(entry(documents.findById(PACKS, packId).orElse(null), binding, version, server));
        }
        return catalog;
    }

    private Map<String, Object> entry(Map<String, Object> pack, Map<String, Object> binding,
                                      Map<String, Object> version, Map<String, Object> server) {
        String packId = text(version.get("packId"));
        String versionName = text(version.get("version"));
        Map<String, Object> manifest = cast(version.get("manifest"));
        Map<String, Object> game = manifest == null ? null : cast(manifest.get("game"));
        Map<String, Object> loader = game == null ? null : cast(game.get("loader"));

        String sha512 = resolveArchiveSha512(version, packId, versionName);

        Long sizeBytes = null;
        PluginStoredFile archive = findArchiveOrNull("packs/" + packId + "@" + versionName + ".mrpack");
        if (archive != null && archive.contentLength() != null) {
            sizeBytes = archive.contentLength();
        }

        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("packId", packId);
        String packName = pack == null ? null : text(pack.get("name"));
        entry.put("packName", packName != null && !packName.isBlank() ? packName
                : packId.replaceAll("(?i)-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", ""));
        entry.put("version", versionName);
        entry.put("channel", text(version.get("channel")));
        entry.put("releasedAt", text(version.get("releasedAt")));
        entry.put("gameVersion", game == null ? null : text(game.get("minecraft")));
        entry.put("loaderType", loader == null ? null : text(loader.get("type")));
        entry.put("loaderVersion", loader == null ? null : text(loader.get("version")));
        entry.put("sha512", sha512);
        entry.put("sizeBytes", sizeBytes);
        entry.put("mrpackPath", "/mip/api/packs/" + packId + "/versions/" + versionName + "/mrpack");
        entry.put("serverId", text(binding.get("serverId")));
        entry.put("serverName", text(server.get("name")));
        entry.put("serverAddress", text(server.get("mcAddress")));
        return entry;
    }

    /** 整包 sha512：优先读版本文档缓存，未缓存则现场计算并回写。 */
    private String resolveArchiveSha512(Map<String, Object> version, String packId, String versionName) {
        String cached = text(version.get("archiveSha512"));
        if (cached != null && !cached.isBlank()) {
            return cached;
        }
        PluginStoredFile stored = findArchiveOrNull("packs/" + packId + "@" + versionName + ".mrpack");
        if (stored == null) {
            return null;
        }
        try (InputStream in = stored.inputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
            String sha512 = HexFormat.of().formatHex(digest.digest());
            Map<String, Object> update = new LinkedHashMap<>(version);
            update.put("archiveSha512", sha512);
            documents.save(VERSIONS, packId + "@" + versionName, update);
            return sha512;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 归档查找：文件缺失时宿主对象存储抛「文件不存在」而非返回 null，
     * 统一降级为 null，避免单个缺失归档炸掉整个目录聚合。
     */
    private PluginStoredFile findArchiveOrNull(String key) {
        try {
            return files.get(key);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 绑定服务器的贡献视图：null = 存在贡献方但该服务器已关闭/删除（目录应排除该条目）；
     * 空Map = 无任何贡献方（minecraft-server 缺失），保持旧语义不带服务器字段。
     */
    private Map<String, Object> bindingServerView(String serverId) {
        List<YmclContributionProvider> providers = context.extensions(YmclContributionProvider.class);
        if (providers.isEmpty()) {
            return Map.of();
        }
        for (YmclContributionProvider provider : providers) {
            Object bindings = provider.serverBindings();
            // 未贡献绑定的 provider（如 mc-interop）default 返回 null；
            // List.of 不接受 null 元素，须先短路。
            if (bindings == null) {
                continue;
            }
            List<?> groups = bindings instanceof List<?> items ? items : List.of(bindings);
            for (Object group : groups) {
                List<?> list = group instanceof List<?> items ? items
                        : group == null ? List.of() : List.of(group);
                for (Object item : list) {
                    if (item instanceof Map<?, ?> view
                            && serverId != null
                            && serverId.equals(String.valueOf(view.get("serverId")))) {
                        if (Boolean.FALSE.equals(view.get("enabled"))) return null;
                        Map<String, Object> copy = new LinkedHashMap<>();
                        view.forEach((key, value) -> copy.put(String.valueOf(key), value));
                        return copy;
                    }
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

}
