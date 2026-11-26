package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.ymcl.domain.resource.YmclResourceCatalog;
import online.yudream.base.plugin.ymcl.domain.resource.YmclResourceMetadata;
import online.yudream.base.plugin.ymcl.domain.resource.YmclResourceRequest;
import online.yudream.base.plugin.ymcl.domain.storage.YmclMirrorSourceReader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 资源身份队列 → 官方元数据校验 → 共用 PDS CAS。请求线程仅查询和排队。 */
public final class YmclResourceProxyService implements AutoCloseable {
    private static final String RESOURCES = "ymcl_pds_resources";
    private static final int MAX_ATTEMPTS = 5;
    public static final Set<String> STATUSES = Set.of("pending", "resolving", "syncing", "ready", "failed", "blocked");
    public static final Set<String> TYPES = Set.of("mod", "modpack", "resourcepack", "shader", "datapack", "world", "other");
    private final PluginDocumentStore documents;
    private final YmclPdsMirrorService mirrors;
    private final YmclResourceCatalog catalog;
    private final YmclMirrorSourceReader reader;
    private final String target;
    private final long maxBytes;
    private final int maxPending;
    private final AtomicBoolean processing = new AtomicBoolean();
    private ScheduledExecutorService worker;
    private volatile boolean closed;

    public record Download(String url, String status, String sha512, Long size) {}

    public YmclResourceProxyService(PluginDocumentStore documents, YmclPdsMirrorService mirrors,
            YmclResourceCatalog catalog, YmclMirrorSourceReader reader, String target, long maxBytes, int maxPending) {
        this.documents = documents;
        this.mirrors = mirrors;
        this.catalog = catalog;
        this.reader = reader;
        this.target = target;
        this.maxBytes = maxBytes;
        this.maxPending = maxPending;
    }

    public boolean enabled() { return !closed && mirrors.enabled() && catalog != null && reader != null; }

    public Map<String, Object> cacheSummary() {
        var summary = new LinkedHashMap<>(YmclPdsCacheSummary.read(documents, RESOURCES, target));
        summary.put("queueLimit", maxPending);
        return summary;
    }

    public void recordDownload(boolean hit) { mirrors.recordDownload(hit); }

    public synchronized void start() {
        if (!enabled() || worker != null) return;
        worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "ymcl-resource-proxy");
            thread.setDaemon(true);
            return thread;
        });
        worker.scheduleWithFixedDelay(() -> {
            try { processPending(); }
            catch (RuntimeException ignored) { /* 持久化队列由下一轮恢复 */ }
        }, 1, 3, TimeUnit.SECONDS);
    }

    public Download download(YmclResourceRequest request, boolean head) {
        if (!enabled()) return new Download(request.sourceUrl(), "disabled", null, null);
        Map<String, Object> row;
        synchronized (this) {
            row = find(request.id()).orElse(null);
            if (row == null && !head) {
                if (documents.findByField(RESOURCES, "queueKey", target + ":work", 1, maxPending).size() >= maxPending) {
                    return new Download(request.sourceUrl(), "busy", null, null);
                }
                row = new LinkedHashMap<>();
                row.put("id", request.id());
                row.put("target", target);
                row.put("provider", request.provider());
                row.put("projectId", request.projectId());
                row.put("versionId", request.versionId());
                row.put("filename", request.filename());
                row.put("path", request.path());
                row.put("attempts", 0);
                row.put("nextAttemptAt", "0");
                row.put("createdAt", String.valueOf(System.currentTimeMillis()));
                state(row, "pending", true);
                save(request.id(), row);
            }
        }
        if (row == null) return new Download(request.sourceUrl(), "miss", null, null);
        String hash = text(row.get("sha512"));
        Long size = row.containsKey("size") ? number(row.get("size")) : null;
        if (Boolean.TRUE.equals(row.get("metadataResolved")) && !"blocked".equals(row.get("status"))
                && hash != null && mirrors.ready(hash).isPresent()) {
            if (head) return new Download(null, "hit", hash, size);
            Optional<String> url = mirrors.downloadUrl(hash);
            if (url.isPresent()) return new Download(url.get(), "hit", hash, size);
        }
        return new Download(request.sourceUrl(), text(row.get("status")), hash, size);
    }

    /** 单线程有界填充；进程重启时恢复 work，失败采用指数退避并在五次后停止。 */
    public void processPending() {
        if (!enabled() || !processing.compareAndSet(false, true)) return;
        try {
            int processed = 0;
            // 先取快照，避免状态变更导致分页位移而跳过当前批次。
            List<Map<String, Object>> jobs = documents.findByField(RESOURCES, "queueKey", target + ":work", 1, maxPending);
            for (Map<String, Object> row : jobs) {
                if (!enabled() || Thread.currentThread().isInterrupted()) return;
                if (number(row.get("nextAttemptAt")) > System.currentTimeMillis()) continue;
                fill(text(row.get("id")));
                if (++processed >= 8) return;
            }
        } finally { processing.set(false); }
    }

    private void fill(String id) {
        Map<String, Object> row;
        synchronized (this) {
            row = find(id).map(LinkedHashMap::new).orElse(null);
            if (row == null || !((target + ":work").equals(row.get("queueKey")))) return;
            row.put("attempts", number(row.get("attempts")) + 1);
            state(row, "resolving", true);
            save(id, row);
        }
        Path temp = null;
        try {
            if (!Boolean.TRUE.equals(row.get("metadataResolved"))) {
                YmclResourceRequest request = YmclResourceRequest.fromPluginPath("/v1/proxy" + row.get("path"));
                YmclResourceMetadata metadata = catalog.resolve(request);
                if (!request.provider().equals(metadata.provider())
                        || (request.provider().equals("curseforge") && !request.versionId().equals(metadata.versionId()))
                        || !request.filename().equals(metadata.filename())
                        || (request.provider().equals("modrinth") && !request.projectId().equals(metadata.projectId()))) {
                    throw new IOException("resource_identity_mismatch");
                }
                if (metadata.size() > maxBytes) throw new IOException("object_too_large");
                row.put("projectId", metadata.projectId());
                row.put("versionId", metadata.versionId());
                row.put("title", metadata.title());
                row.put("type", metadata.type());
                row.put("categories", metadata.categories());
                row.put("gameVersions", metadata.gameVersions());
                row.put("loaders", metadata.loaders());
                row.put("sha512", metadata.sha512());
                row.put("sha1", metadata.sha1());
                row.put("size", metadata.size());
                row.put("sourceUrls", metadata.sources());
                row.put("categoryPath", metadata.categoryPath());
                row.put("metadataResolved", true);
            }
            state(row, "syncing", true);
            synchronized (this) { save(id, row); }
            String hash = text(row.get("sha512"));
            if (hash == null || mirrors.ready(hash).isEmpty()) {
                temp = Files.createTempFile("ymcl-resource-", ".object");
                long size = number(row.get("size"));
                if (size <= 0 || size > maxBytes) throw new IOException("object_too_large");
                reader.downloadVerified(hash, text(row.get("sha1")), size, strings(row.get("sourceUrls")), temp);
                if (Files.size(temp) != size) throw new IOException("source_size_mismatch");
                String actual512 = digest(temp, "SHA-512"), actual1 = digest(temp, "SHA-1");
                if ((hash != null && !hash.equals(actual512))
                        || (row.get("sha1") != null && !row.get("sha1").equals(actual1))) throw new IOException("source_hash_mismatch");
                mirrors.storeVerified(temp, actual512, actual1, size, text(row.get("categoryPath")));
                row.put("sha512", actual512);
                row.put("sha1", actual1);
            }
            if (closed) return;
            row.remove("error");
            state(row, "ready", false);
            synchronized (this) { save(id, row); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            synchronized (this) {
                if (closed) return;
                String error = safeError(e);
                boolean blocked = Set.of("resource_distribution_disabled", "resource_curseforge_key_missing").contains(error);
                long attempts = number(row.get("attempts"));
                row.put("error", error);
                row.put("nextAttemptAt", String.valueOf(System.currentTimeMillis() + 30_000L * (1L << Math.min(attempts, 5))));
                state(row, blocked ? "blocked" : "failed", !blocked && attempts < MAX_ATTEMPTS);
                save(id, row);
            }
        } finally {
            if (temp != null) try { Files.deleteIfExists(temp); } catch (IOException ignored) {}
        }
    }

    public synchronized boolean retry(String id) {
        Map<String, Object> row = find(id).map(LinkedHashMap::new).orElse(null);
        if (!enabled() || row == null || Set.of("pending", "resolving", "syncing").contains(row.get("status"))) return false;
        if (documents.findByField(RESOURCES, "queueKey", target + ":work", 1, maxPending).size() >= maxPending) return false;
        row.put("attempts", 0);
        row.put("metadataResolved", false);
        row.put("nextAttemptAt", "0");
        row.remove("error");
        state(row, "pending", true);
        save(id, row);
        return true;
    }

    public Map<String, Object> resourcePage(int page, int size, String provider, String type, String status, String query) {
        List<Map<String, Object>> items = new ArrayList<>();
        long total = 0;
        for (int batch = 1; ; batch++) {
            List<Map<String, Object>> rows = documents.findByField(RESOURCES, "target", target, batch, 200);
            for (Map<String, Object> row : rows) {
                if ((provider != null && !provider.equals(row.get("provider"))) || (type != null && !type.equals(row.get("type")))
                        || (status != null && !status.equals(row.get("status")))) continue;
                if (query != null && !query.isBlank()) {
                    String text = row.get("title") + " " + row.get("filename") + " " + row.get("projectId") + " " + row.get("sha512");
                    if (!text.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))) continue;
                }
                if (total >= (long) (page - 1) * size && total < (long) page * size) items.add(view(row));
                total++;
            }
            if (rows.size() < 200) break;
        }
        return Map.of("items", items, "total", total, "page", page, "size", size);
    }

    private static Map<String, Object> view(Map<String, Object> row) {
        Map<String, Object> view = new LinkedHashMap<>();
        for (String key : List.of("id", "provider", "type", "title", "projectId", "versionId", "filename", "categories",
                "gameVersions", "loaders", "sha512", "sha1", "size", "status", "attempts", "error", "categoryPath",
                "createdAt", "updatedAt", "nextAttemptAt")) if (row.get(key) != null) view.put(key, row.get(key));
        return view;
    }
    private Optional<Map<String, Object>> find(String id) { return documents.findById(RESOURCES, target + ":" + id); }
    private void save(String id, Map<String, Object> row) {
        row.put("updatedAt", String.valueOf(System.currentTimeMillis()));
        documents.save(RESOURCES, target + ":" + id, row);
    }
    private void state(Map<String, Object> row, String status, boolean work) {
        row.put("status", status);
        row.put("queueKey", target + (work ? ":work" : ":done"));
    }
    private static String safeError(Exception e) {
        String value = e.getMessage();
        return value != null && (value.matches("(resource|source|object|remote)_[a-z_0-9]{1,64}")
                || value.matches("PDS\\.[A-Za-z0-9_.]{1,128}")) ? value : "resource_cache_failed";
    }
    private static String digest(Path file, String algorithm) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            try (var input = Files.newInputStream(file)) {
                byte[] bytes = new byte[65536];
                int count;
                while ((count = input.read(bytes)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("source_interrupted");
                    digest.update(bytes, 0, count);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static String text(Object value) { return value instanceof String s ? s : null; }
    private static long number(Object value) {
        try { return Long.parseLong(String.valueOf(value)); }
        catch (NumberFormatException e) { return 0; }
    }
    private static List<String> strings(Object value) {
        return value instanceof List<?> list ? list.stream().filter(String.class::isInstance).map(String.class::cast).toList() : List.of();
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (worker != null) worker.shutdownNow();
        if (catalog != null) catalog.close();
        if (reader != null) reader.close();
    }
}
