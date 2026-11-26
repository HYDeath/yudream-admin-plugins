package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.ymcl.domain.storage.YmclMirrorSourceReader;
import online.yudream.base.plugin.ymcl.domain.storage.YmclRemoteObjectStore;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 持久化镜像队列。版本只保存原始来源，读清单时才投影可用的镜像来源。 */
public final class YmclPdsMirrorService implements AutoCloseable {
    private static final String OBJECTS = "ymcl_pds_objects";
    private static final int MAX_ATTEMPTS = 5;
    private final PluginDocumentStore documents;
    private final PluginFileStore files;
    private final YmclRemoteObjectStore remote;
    private final YmclMirrorSourceReader reader;
    private final String target;
    private final long maxBytes;
    private final String publicOrigin;
    private final YmclPdsRequestStats requestStats;
    private final Map<String, YmclRemoteObjectStore.DownloadLink> links = new LinkedHashMap<>();
    private final Object uploadLock = new Object();
    private ScheduledExecutorService worker;
    private volatile boolean closed;

    public YmclPdsMirrorService(PluginDocumentStore documents, PluginFileStore files,
            YmclRemoteObjectStore remote, YmclMirrorSourceReader reader, String target, long maxBytes,
            String publicOrigin) {
        this(documents, files, remote, reader, target, maxBytes, publicOrigin, null);
    }

    public YmclPdsMirrorService(PluginDocumentStore documents, PluginFileStore files,
            YmclRemoteObjectStore remote, YmclMirrorSourceReader reader, String target, long maxBytes,
            String publicOrigin, YmclPdsRequestStats requestStats) {
        this.documents = documents;
        this.files = files;
        this.remote = remote;
        this.reader = reader;
        this.target = target;
        this.maxBytes = maxBytes;
        this.publicOrigin = publicOrigin == null ? "" : publicOrigin.replaceAll("/+$", "");
        this.requestStats = requestStats;
    }

    public Map<String, Object> cacheSummary() { return YmclPdsCacheSummary.read(documents, OBJECTS, target); }
    public void recordDownload(boolean hit) { if (requestStats != null) requestStats.record(target, hit); }
    public Map<String, Object> downloadSummary() {
        return requestStats == null ? Map.of("requests", 0, "hits", 0, "fallbacks", 0, "since", "0")
                : requestStats.summary(target);
    }

    public static YmclPdsMirrorService disabled(PluginDocumentStore documents, PluginFileStore files) {
        return new YmclPdsMirrorService(documents, files, null, null, "disabled", 0, "");
    }

    public boolean enabled() { return remote != null && !closed; }

    public synchronized void start() {
        if (!enabled() || worker != null) return;
        worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "ymcl-pds-mirror");
            thread.setDaemon(true);
            return thread;
        });
        worker.scheduleWithFixedDelay(() -> {
            try { processPending(); }
            catch (RuntimeException ignored) { /* 存储临时异常保留队列，下一轮恢复 */ }
        }, 3, 5, TimeUnit.SECONDS);
    }

    public Map<String, Object> enqueueManifest(Map<String, Object> manifest) {
        if (!enabled()) return Map.of("enabled", false);
        int accepted = 0;
        try {
            for (Map<String, Object> entry : maps(manifest.get("files"))) {
                if (enqueue(entry, false)) accepted++;
            }
            return Map.of("enabled", true, "queued", accepted);
        } catch (RuntimeException e) {
            // 整包已经发布，镜像排队失败不能让发布结果伪装成未发布；管理员可以补同步。
            return Map.of("enabled", true, "queued", accepted, "error", "enqueue_failed");
        }
    }

    public Optional<Map<String, Object>> enqueueVersion(String packId, String version) {
        return documents.findById("ymcl_pack_versions", packId + "@" + version)
                .filter(value -> value.get("manifest") instanceof Map<?, ?>)
                .map(value -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> manifest = (Map<String, Object>) value.get("manifest");
                    return enqueueManifest(manifest);
                });
    }

    public synchronized boolean enqueue(Map<String, Object> entry, boolean retry) {
        if (!enabled()) return false;
        String hash = hash(text(entry.get("sha512")));
        if (hash == null) return false;
        Map<String, Object> existing = object(hash).orElse(null);
        if (existing != null && !retry && "ready".equals(existing.get("status"))) return false;
        Map<String, Object> job = existing == null ? new LinkedHashMap<>() : new LinkedHashMap<>(existing);
        LinkedHashSet<String> urls = new LinkedHashSet<>(strings(job.get("sourceUrls")));
        boolean local = Boolean.TRUE.equals(job.get("local"));
        for (Map<String, Object> source : maps(entry.get("sources"))) {
            if ("cas".equals(source.get("type"))) local = true;
            if ("http".equals(source.get("type")) && source.get("url") instanceof String url
                    && url.length() <= 8192 && urls.size() < 16) urls.add(url);
        }
        job.put("sha512", hash);
        job.put("target", target);
        job.put("local", local);
        job.put("sourceUrls", new ArrayList<>(urls));
        if (existing == null || retry) {
            job.put("expectedSize", number(entry.get("size")));
            job.put("attempts", 0);
            job.put("nextAttemptAt", "0");
            job.remove("error");
            state(job, "pending");
        }
        save(hash, job);
        return existing == null || retry;
    }

    public synchronized boolean retry(String sha512) {
        String hash = hash(sha512);
        if (!enabled() || hash == null) return false;
        Map<String, Object> job = object(hash).map(LinkedHashMap::new).orElse(null);
        if (job == null || "syncing".equals(job.get("status"))) return false;
        job.put("attempts", 0);
        job.put("nextAttemptAt", "0");
        job.remove("error");
        state(job, "pending");
        synchronized (links) { links.remove(hash); }
        save(hash, job);
        return true;
    }

    /** 启动后恢复 pending/syncing；重试失败任务最多五次，避免永久占用工作队列。 */
    public void processPending() {
        if (!enabled()) return;
        int processed = 0;
        for (String status : List.of("syncing", "pending", "failed")) {
            for (int page = 1; ; page++) {
                List<Map<String, Object>> rows = documents.findByField(OBJECTS, "queueKey", target + ":" + status, page, 32);
                for (Map<String, Object> job : rows) {
                    if (!enabled() || Thread.currentThread().isInterrupted()) return;
                    if (number(job.get("nextAttemptAt")) > System.currentTimeMillis()) continue;
                    sync(text(job.get("sha512")));
                    if (++processed >= 8) return;
                }
                if (rows.size() < 32) break;
            }
        }
    }

    private void sync(String hash) {
        Map<String, Object> job;
        synchronized (this) {
            job = object(hash).map(LinkedHashMap::new).orElse(null);
            if (job == null || "ready".equals(job.get("status"))) return;
            job.put("attempts", number(job.get("attempts")) + 1);
            state(job, "syncing");
            save(hash, job);
        }
        Path temp = null;
        try {
            temp = Files.createTempFile("ymcl-pds-", ".object");
            materialize(job, temp);
            long size = Files.size(temp);
            String sha1 = digest(temp, "SHA-1");
            storeVerified(temp, hash, sha1, size, "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // syncing 文档由下次启用恢复
        } catch (Exception e) {
            synchronized (this) {
                if (closed) return;
                Map<String, Object> failed = new LinkedHashMap<>(object(hash).orElse(job));
                long attempts = number(failed.get("attempts"));
                failed.put("error", safeError(e));
                failed.put("nextAttemptAt", String.valueOf(System.currentTimeMillis() + 30_000L * (1L << Math.min(attempts, 5))));
                state(failed, "failed");
                if (attempts >= MAX_ATTEMPTS) failed.put("queueKey", target + ":exhausted");
                save(hash, failed);
            }
        } finally {
            if (temp != null) try { Files.deleteIfExists(temp); } catch (IOException ignored) {}
        }
    }

    /** MR/CF 与整合包共用同一 CAS 索引和上传锁；同内容只发布一次。 */
    public void storeVerified(Path file, String sha512, String sha1, long size, String categoryPath)
            throws IOException, InterruptedException {
        if (!enabled()) throw new IOException("remote_disabled");
        if (hash(sha512) == null || size < 0 || size > maxBytes || Files.size(file) != size
                || !matches(file, sha512, size) || !digest(file, "SHA-1").equals(sha1)) {
            throw new IOException("object_integrity_mismatch");
        }
        synchronized (uploadLock) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (ready(sha512).isPresent()) return;
            var stored = remote.upload(file, sha512, sha1, size, categoryPath);
            if (stored.size() != size || !sha1.equalsIgnoreCase(stored.sha1())) throw new IOException("remote_integrity_mismatch");
            synchronized (this) {
                if (closed) throw new IOException("remote_disabled");
                Map<String, Object> ready = new LinkedHashMap<>(object(sha512).orElse(Map.of()));
                ready.put("target", target);
                ready.put("sha512", sha512);
                ready.put("fileId", stored.fileId());
                ready.put("size", size);
                ready.put("sha1", sha1);
                ready.put("categoryPath", categoryPath == null ? "" : categoryPath);
                ready.remove("error");
                state(ready, "ready");
                save(sha512, ready);
            }
        }
    }

    private void materialize(Map<String, Object> job, Path temp) throws IOException, InterruptedException {
        long expected = number(job.get("expectedSize"));
        if (expected < 0 || expected > maxBytes) throw new IOException("object_too_large");
        String hash = text(job.get("sha512"));
        boolean copied = false;
        if (Boolean.TRUE.equals(job.get("local"))) {
            try {
                var stored = files.get("cas/" + hash);
                if (stored != null) {
                    try (InputStream input = stored.inputStream(); var output = Files.newOutputStream(temp)) {
                        long length = 0;
                        byte[] buffer = new byte[65536];
                        int n;
                        while ((n = input.read(buffer)) != -1) {
                            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                            length += n;
                            if (length > maxBytes) throw new IOException("object_too_large");
                            output.write(buffer, 0, n);
                        }
                    }
                    copied = matches(temp, hash, expected);
                }
            } catch (RuntimeException | IOException ignored) { /* 本地缺失时尝试已登记的 HTTP 来源 */ }
        }
        if (!copied) reader.download(hash, expected, strings(job.get("sourceUrls")), temp);
        if (Files.size(temp) > maxBytes || !matches(temp, hash, expected)) throw new IOException("object_integrity_mismatch");
    }

    private static boolean matches(Path file, String hash, long expected) throws IOException {
        return (expected == 0 || Files.size(file) == expected) && hash.equals(digest(file, "SHA-512"));
    }

    private static String digest(Path file, String algorithm) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            try (InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public Optional<String> downloadUrl(String sha512) {
        if (!enabled()) return Optional.empty();
        Map<String, Object> job = ready(sha512).orElse(null);
        if (job == null) return Optional.empty();
        synchronized (links) {
            var link = links.get(sha512);
            if (link != null && link.expiresAt().isAfter(Instant.now().plusSeconds(60))) return Optional.of(link.url());
        }
        try {
            var link = remote.downloadLink(text(job.get("fileId")));
            synchronized (links) {
                if (links.size() >= 1024) links.remove(links.keySet().iterator().next());
                links.put(sha512, link);
            }
            return Optional.of(link.url());
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (IOException | RuntimeException ignored) { /* 控制面不可用时走本地 CAS 或原始来源 */ }
        return Optional.empty();
    }

    public Optional<Map<String, Object>> ready(String sha512) {
        if (!enabled() || hash(sha512) == null) return Optional.empty();
        try { return object(sha512).filter(value -> "ready".equals(value.get("status"))); }
        catch (RuntimeException ignored) { return Optional.empty(); }
    }

    public Optional<String> originalUrl(String sha512) {
        if (!enabled() || hash(sha512) == null) return Optional.empty();
        Optional<Map<String, Object>> job;
        try { job = object(sha512); }
        catch (RuntimeException e) { return Optional.empty(); }
        return job.stream().flatMap(value -> strings(value.get("sourceUrls")).stream()).filter(url -> {
            try {
                var uri = java.net.URI.create(url);
                return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
            } catch (IllegalArgumentException e) { return false; }
        }).findFirst();
    }

    public String gatewayUrl(String origin, String sha512) {
        return (publicOrigin.isBlank() ? origin.replaceAll("/+$", "") : publicOrigin)
                + "/api/plugins/ymcl-adapter/mip/objects/" + sha512.toLowerCase(Locale.ROOT);
    }

    public List<Map<String, Object>> sources(Map<String, Object> entry, String origin, boolean includePending) {
        String hash = hash(text(entry.get("sha512")));
        List<Map<String, Object>> sources = new ArrayList<>();
        if (hash != null && enabled() && (includePending || ready(hash).isPresent())) {
            sources.add(Map.of("type", "http", "url", gatewayUrl(origin, hash)));
        }
        for (Map<String, Object> source : maps(entry.get("sources"))) {
            Map<String, Object> copy = new LinkedHashMap<>(source);
            if (hash != null && "cas".equals(copy.get("type"))) copy.put("url", gatewayUrl(origin, hash));
            if (sources.stream().noneMatch(value -> java.util.Objects.equals(value.get("url"), copy.get("url")))) sources.add(copy);
        }
        sources.sort(java.util.Comparator.comparing(source -> !"ftp".equals(source.get("distribution"))));
        return sources;
    }

    public Map<String, Object> objectPage(int page, int size, String status) {
        return objectPage(page, size, status, null);
    }

    public Map<String, Object> objectPage(int page, int size, String status, String query) {
        String field = status == null ? "target" : "stateKey";
        String value = status == null ? target : target + ":" + status;
        long total = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        for (int batch = 1; ; batch++) {
            List<Map<String, Object>> rows = documents.findByField(OBJECTS, field, value, batch, 200);
            for (Map<String, Object> row : rows) {
                if (query != null && !String.valueOf(row.get("sha512")).contains(query.toLowerCase(Locale.ROOT))) continue;
                if (total >= (long) (page - 1) * size && total < (long) page * size) {
                    Map<String, Object> view = new LinkedHashMap<>();
                    for (String key : List.of("sha512", "status", "attempts", "error", "size", "expectedSize", "updatedAt", "nextAttemptAt")) {
                        if (row.containsKey(key)) view.put(key, row.get(key));
                    }
                    items.add(view);
                }
                total++;
            }
            if (rows.size() < 200) break;
        }
        return Map.of("items", items, "total", total, "page", page, "size", size);
    }

    private Optional<Map<String, Object>> object(String sha512) { return documents.findById(OBJECTS, target + ":" + sha512); }
    private void state(Map<String, Object> job, String status) {
        job.put("status", status);
        job.put("stateKey", target + ":" + status);
        job.put("queueKey", target + ":" + status);
    }
    private void save(String hash, Map<String, Object> job) {
        job.put("updatedAt", String.valueOf(System.currentTimeMillis()));
        documents.save(OBJECTS, target + ":" + hash, job);
    }
    public static String hash(String value) {
        return value != null && value.matches("(?i)[0-9a-f]{128}") ? value.toLowerCase(Locale.ROOT) : null;
    }
    private static String safeError(Exception e) {
        String value = e.getMessage();
        return value != null && (value.matches("PDS\\.[A-Za-z0-9_.]{1,128}")
                || value.matches("(object|source|remote)_[a-z_0-9]{1,64}")) ? value : "sync_failed";
    }
    private static String text(Object value) { return value instanceof String s ? s : null; }
    private static long number(Object value) {
        try { return value == null ? 0 : Long.parseLong(String.valueOf(value)); }
        catch (NumberFormatException e) { return 0; }
    }
    private static List<String> strings(Object value) {
        return value instanceof List<?> list ? list.stream().filter(String.class::isInstance).map(String.class::cast).toList() : List.of();
    }
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> maps(Object value) {
        return value instanceof List<?> list ? list.stream().filter(Map.class::isInstance).map(item -> (Map<String, Object>) item).toList() : List.of();
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (worker != null) worker.shutdownNow();
        if (remote != null) remote.close();
        if (reader != null) reader.close();
        synchronized (links) { links.clear(); }
    }
}
