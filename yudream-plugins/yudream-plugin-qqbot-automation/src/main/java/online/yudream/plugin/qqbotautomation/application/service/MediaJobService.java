package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.messaging.*;
import online.yudream.base.plugin.spi.system.media.*;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.qqbotautomation.application.dto.MediaJobTestRequest;
import online.yudream.plugin.qqbotautomation.bootstrap.QqbotAutomationPlugin;
import online.yudream.plugin.qqbotautomation.infrastructure.media.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;

/** 有界媒体队列：插件内解析下载，经宿主官方媒体、文件与消息能力交付。 */
public class MediaJobService implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(MediaJobService.class.getName());
    private static final long FILE_TTL = Duration.ofHours(6).toMillis();
    private static final long DEDUP_TTL = Duration.ofMinutes(10).toMillis();
    private final AutomationPolicyService policies;
    private final PluginDocumentStore documents;
    private final FrameworkServices framework;
    private final MediaResolver resolver;
    private static final long VIDEO_LIMIT = 30_000_000;
    private static final long FILE_LIMIT = 200_000_000;
    private final AutoCloseable http;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), Thread.ofPlatform().daemon().name("qqbot-media-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());
    private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("qqbot-media-cleanup").factory());
    private final Map<String, Long> recent = new LinkedHashMap<>();
    private final Map<String, Work> active = new HashMap<>();
    private volatile boolean closed;

    public MediaJobService(AutomationPolicyService policies, PluginDocumentStore documents, FrameworkServices framework,
                           MediaStorageSettings ignoredLegacySettings) {
        this(policies, documents, framework, new PlatformMediaHttp(framework.render()));
    }
    private MediaJobService(AutomationPolicyService policies, PluginDocumentStore documents, FrameworkServices framework,
                            PlatformMediaHttp http) {
        this(policies, documents, framework, new NativeMediaResolver(http), http);
    }
    MediaJobService(AutomationPolicyService policies, PluginDocumentStore documents, FrameworkServices framework,
                    MediaResolver resolver, AutoCloseable http) {
        this.policies = policies; this.documents = documents; this.framework = framework;
        this.resolver = resolver; this.http = http;
        cleaner.scheduleWithFixedDelay(this::cleanup, 10, 600, TimeUnit.SECONDS);
    }
    public void handle(PluginEvent event) {
        if (closed || event.connectionId() == null || event.channelId() == null) return;
        var policy = policies.resolve(event.connectionId(), event.channelId());
        if (!policy.enabled() || !policy.mediaEnabled()) return;
        // 一条入站仅处理一个作品，图文最多 5 次回复，留在官方单消息回复额度内。
        var links = NativeMediaResolver.links(event.content());
        if (links.isEmpty()) return;
        try {
            boolean official = framework.messaging().connections().stream().anyMatch(c -> Objects.equals(c.id(), event.connectionId()) && "official".equals(c.protocol()));
            enqueue(links.getFirst(), new Target(event.connectionId(), event.platform(), event.selfId(), event.channelId(), replyTo(event), official), "EVENT");
        } catch (RuntimeException error) { LOG.warning("[QQ 群自动化] 媒体任务未入队：" + safeError(error)); }
    }
    public String startTest(MediaJobTestRequest request) {
        if (request == null) throw new IllegalArgumentException("请选择连接、群与分享链接");
        var links = NativeMediaResolver.links(request.sourceUrl());
        if (links.isEmpty()) throw new IllegalArgumentException("请填写抖音或 B 站公开分享链接");
        var connection = framework.messaging().connections().stream().filter(c -> Objects.equals(c.id(), request.connectionId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("消息连接不可用"));
        if (request.channelId() == null || request.channelId().isBlank()) throw new IllegalArgumentException("请选择目标群");
        if (framework.messaging().groups(connection.id()).stream().noneMatch(g -> request.channelId().equals(g.id())))
            throw new IllegalArgumentException("目标群不属于所选连接");
        return enqueue(links.getFirst(), new Target(connection.id(), connection.platform(), connection.userId(), request.channelId(), Map.of(), "official".equals(connection.protocol())), "MANUAL_TEST");
    }
    private synchronized String enqueue(String url, Target target, String trigger) {
        if (closed) throw new IllegalStateException("插件已停用");
        long now = System.currentTimeMillis();
        recent.entrySet().removeIf(e -> now - e.getValue() > DEDUP_TTL);
        String key = target.connectionId + ":" + target.channelId + ":" + url;
        if (trigger.equals("EVENT") && recent.containsKey(key)) return null;
        if (active.values().stream().filter(w -> w.target.connectionId.equals(target.connectionId) && w.target.channelId.equals(target.channelId)).count() >= 2)
            throw new IllegalArgumentException("该群已有媒体任务等待处理");
        String id = UUID.randomUUID().toString();
        Work work = new Work(id, url, target, now);
        documents.save("media-job", id, new LinkedHashMap<>(Map.of("id", id, "connectionId", target.connectionId, "channelId", target.channelId,
                "sourceUrl", url, "trigger", trigger, "status", "QUEUED", "createdAt", now)));
        active.put(id, work);
        try { workers.execute(() -> run(work)); }
        catch (RejectedExecutionException error) { active.remove(id); update(id, "FAILED", Map.of("error", "媒体队列已满，请稍后重试")); throw new IllegalArgumentException("媒体队列已满，请稍后重试"); }
        if (recent.size() >= 1000) recent.remove(recent.keySet().iterator().next());
        recent.put(key, now);
        return id;
    }
    private void run(Work work) {
        Path directory = null;
        boolean sending = false;
        try {
            checkOpen();
            if (System.currentTimeMillis() - work.createdAt > 60_000) throw new IllegalStateException("媒体任务等待超时，请重新发送链接");
            update(work.id, "RUNNING", Map.of("startedAt", System.currentTimeMillis()));
            var post = resolver.resolve(work.url);
            if (post.assets().isEmpty() || post.assets().size() > 5) throw new IllegalArgumentException("未解析到可发送媒体");
            directory = Files.createTempDirectory("yudream-qqbot-media-");
            List<Prepared> prepared = new ArrayList<>();
            long originalBytes = 0, deliveredBytes = 0;
            List<String> notes = new ArrayList<>();
            if (post.note() != null && !post.note().isBlank()) notes.add(post.note());
            for (var asset : post.assets()) {
                checkOpen();
                var download = resolver.download(asset, directory.resolve("source-" + prepared.size()));
                long size = Files.size(download.path());
                if (size <= 0 || size > FILE_LIMIT) throw new IllegalArgumentException("媒体为空或超过 200 MB");
                if (!download.contentType().startsWith("video/") && size > 20_000_000) throw new IllegalArgumentException("图片超过 20 MB");
                originalBytes += size;
                int index = prepared.size();
                String filename = filename(post.title(), index, download.contentType());
                String objectKey = "media/" + work.id + "/" + filename;
                registerAsset(objectKey);
                try (var input = Files.newInputStream(download.path())) {
                    framework.files(QqbotAutomationPlugin.CODE).put(objectKey, input, size, download.contentType());
                }
                PluginMessageContent.Type type = PluginMessageContent.Type.IMAGE;
                long selectedBytes = size;
                if (download.contentType().startsWith("video/")) {
                    type = PluginMessageContent.Type.VIDEO;
                    if (size > VIDEO_LIMIT) {
                        String outputKey = "media/" + work.id + "/compressed-" + index + ".mp4";
                        registerAsset(outputKey);
                        try {
                            checkOpen();
                            var result = framework.media(QqbotAutomationPlugin.CODE).compressVideo(
                                    new PluginVideoCompressionRequest(objectKey, outputKey, 28_000_000));
                            checkOpen();
                            if (result != null && result.compressed() && outputKey.equals(result.objectKey())
                                    && result.outputBytes() > 0 && result.outputBytes() < size) {
                                objectKey = outputKey;
                                selectedBytes = result.outputBytes();
                            }
                            if (result != null && result.message() != null && !result.message().isBlank()) notes.add(result.message());
                        } catch (RuntimeException error) {
                            checkOpen();
                            notes.add("系统媒体压缩不可用，保留原文件：" + safeError(error));
                        }
                        if (selectedBytes > VIDEO_LIMIT) {
                            type = PluginMessageContent.Type.FILE;
                            notes.add("视频超过 30 MB，改为文件发送");
                        }
                    }
                }
                deliveredBytes += selectedBytes;
                prepared.add(new Prepared(objectKey, filename, type));
            }
            update(work.id, "RUNNING", Map.of("title", post.title(), "originalBytes", originalBytes, "deliveredBytes", deliveredBytes,
                    "deliveryType", prepared.getFirst().type.name(), "note", String.join("；", notes)));
            for (int index = 0; index < prepared.size(); index++) {
                checkOpen();
                if (!work.target.referrer.isEmpty() && System.currentTimeMillis() - work.createdAt > 240_000)
                    throw new IllegalStateException("被动回复时限即将到期，请重新发送链接");
                var item = prepared.get(index);
                String signed = framework.filePreview().signedFileUrl(QqbotAutomationPlugin.CODE, item.objectKey, item.filename);
                if (signed == null || signed.isBlank()) throw new IllegalStateException("系统文件预览未配置公网访问地址");
                sending = true;
                checkOpen();
                deliver(work.target, item.type, signed, item.filename);
                checkOpen();
                update(work.id, "RUNNING", Map.of("sentCount", index + 1));
                sending = false;
            }
            sendComments(work, post, prepared.size());
            checkOpen();
            update(work.id, "COMPLETED", Map.of());
        } catch (Exception error) {
            boolean cancelled = closed || Thread.currentThread().isInterrupted() || error instanceof InterruptedException;
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            update(work.id, cancelled ? "CANCELLED" : sending ? "SEND_FAILED" : "FAILED", Map.of("error", cancelled ? "插件停用或任务取消" : safeError(error)));
            if (!cancelled) LOG.warning("[QQ 群自动化] 媒体任务失败：" + work.id + " " + safeError(error) + "；位置：" + errorLocation(error));
        } finally {
            if (directory != null) deleteTree(directory);
            synchronized (this) { active.remove(work.id); }
        }
    }
    private void sendComments(Work work, MediaResolver.Post post, int mediaSent) throws Exception {
        try {
            checkOpen();
            if (work.target.official && !work.target.referrer.isEmpty() && mediaSent >= 5)
                throw new IllegalStateException("本条消息的 5 次被动回复额度已被图文占满");
            checkReplyDeadline(work);
            var comments = resolver.comments(post).stream().limit(10).toList();
            update(work.id, "RUNNING", Map.of("commentCount", comments.size(), "commentSent", false));
            if (comments.isEmpty()) return;
            checkReplyDeadline(work);
            var renderer = framework.render();
            if (renderer == null) throw new IllegalStateException("系统消息渲染能力不可用");
            var pending = renderer.html(CommentCard.html(post, comments), "#comments-card").toCompletableFuture();
            online.yudream.base.plugin.spi.system.render.PluginRenderedImage image;
            try { image = pending.get(30, TimeUnit.SECONDS); }
            finally { if (!pending.isDone()) pending.cancel(true); }
            checkOpen();
            if (image == null || !Set.of("image/png", "image/jpeg", "image/webp").contains(image.contentType()))
                throw new IllegalStateException("评论渲染未返回可用图片");
            byte[] bytes = image.content();
            if (bytes.length == 0 || bytes.length > 20_000_000) throw new IllegalStateException("评论图片为空或超过 20 MB");
            String name = filename("评论", 0, image.contentType());
            String objectKey = "media/" + work.id + "/" + name;
            registerAsset(objectKey);
            framework.files(QqbotAutomationPlugin.CODE).put(objectKey, new ByteArrayInputStream(bytes), bytes.length, image.contentType());
            String signed = framework.filePreview().signedFileUrl(QqbotAutomationPlugin.CODE, objectKey, name);
            if (signed == null || signed.isBlank()) throw new IllegalStateException("系统文件预览未配置公网访问地址");
            checkReplyDeadline(work);
            deliver(work.target, PluginMessageContent.Type.IMAGE, signed, name);
            checkOpen();
            update(work.id, "RUNNING", Map.of("commentSent", true));
        } catch (Exception error) {
            // 评论为附加交付：失败不重发已成功的视频；停用/取消仍交回任务生命周期处理。
            if (error instanceof InterruptedException) { Thread.currentThread().interrupt(); throw error; }
            checkOpen();
            update(work.id, "RUNNING", Map.of("commentSent", false, "commentError", safeError(error)));
            LOG.warning("[QQ 群自动化] 评论图片未发送：" + work.id + " " + safeError(error));
        }
    }
    private void checkReplyDeadline(Work work) {
        checkOpen();
        if (!work.target.referrer.isEmpty() && System.currentTimeMillis() - work.createdAt > 240_000)
            throw new IllegalStateException("被动回复时限即将到期，请重新发送链接");
    }
    private void deliver(Target target, PluginMessageContent.Type type, String signed, String filename) throws Exception {
        CompletableFuture<?> pending;
        if (target.official) {
            // 官方适配器也用原生 segments 记录发送历史，纯媒体须保留完整分段，避免成功发送后记账失败。
            var payload = new LinkedHashMap<String, Object>(target.referrer);
            payload.put("group_id", target.channelId);
            payload.put("message", List.of(Map.of("type", type.name().toLowerCase(Locale.ROOT), "data", Map.of("uri", signed))));
            if (type == PluginMessageContent.Type.FILE) {
                // 官方原生 segment 的 uploadHint 会丢弃文件名；显式 media 保留名称，同时保留 segments 供发送历史记账。
                payload.put("msg_type", 7);
                payload.put("media", Map.of("file_type", 4, "url", signed, "file_name", filename));
            }
            pending = framework.messagingRaw().invoke(target.connectionId, "send_group_message", payload).toCompletableFuture();
        } else {
            // 类型化媒体的 content 是媒体 URI；附件会被 Milky 另追加一次。
            var content = new PluginMessageContent(type, signed, List.of(), target.referrer);
            pending = framework.messaging().send(new PluginMessageRequest(target.connectionId, target.platform, target.selfId, target.channelId, content)).toCompletableFuture();
        }
        Object result;
        try { result = pending.get(45, TimeUnit.SECONDS); }
        finally { if (!pending.isDone()) pending.cancel(true); }
        if (target.official) {
            // message_seq/message_id 可能由宿主以入站引用兜底；完成状态必须有平台真正返回的出站 ID。
            if (!(result instanceof Map<?, ?> response) || List.of("id", "msg_id").stream().noneMatch(key -> {
                Object id = response.get(key);
                return id != null && !String.valueOf(id).isBlank();
            })) throw new IllegalStateException("官方机器人未返回发送回执，请检查连接状态");
        } else if (!(result instanceof PluginMessageResult response) || response.degraded() || response.messageIds().isEmpty()) {
            throw new IllegalStateException("消息未成功交付或已被连接降级，请检查连接能力");
        }
    }
    private void registerAsset(String objectKey) {
        // 上传前登记；上传、压缩、签名或发送失败时也能回收两个对象。
        documents.save("media-asset", objectKey, Map.of("id", objectKey, "expiresAt", System.currentTimeMillis() + FILE_TTL));
    }
    private static String filename(String title, int index, String type) {
        String clean = title == null ? "媒体" : title.replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|]", "_").strip();
        if (clean.isBlank()) clean = "媒体";
        clean = clean.substring(0, Math.min(clean.length(), 60));
        String extension = switch (type) { case "video/mp4" -> ".mp4"; case "image/gif" -> ".gif"; case "image/png" -> ".png"; case "image/webp" -> ".webp"; default -> ".jpg"; };
        return clean + "-" + (index + 1) + extension;
    }
    public List<Map<String, Object>> page(int page, int size) { return documents.findAll("media-job", Math.max(1, page), Math.max(1, Math.min(size, 100))); }
    public long total() { return documents.count("media-job"); }
    public Map<String, Object> find(String id) { return id == null ? null : documents.findById("media-job", id).orElse(null); }
    public synchronized long clear() {
        if (!active.isEmpty()) throw new IllegalArgumentException("还有媒体任务处理中，请等待结束后清空");
        long deleted = 0;
        while (true) {
            var batch = documents.findAll("media-job", 1, 100);
            if (batch.isEmpty()) return deleted;
            for (var job : batch) { documents.delete("media-job", String.valueOf(job.get("id"))); deleted++; }
        }
    }
    private synchronized void update(String id, String status, Map<String, Object> extra) {
        if (closed && !status.equals("CANCELLED")) return;
        documents.findById("media-job", id).ifPresent(existing -> {
            var changed = new LinkedHashMap<>(existing);
            changed.putAll(extra); changed.put("status", status);
            if (!Set.of("QUEUED", "RUNNING").contains(status)) changed.put("completedAt", System.currentTimeMillis());
            documents.save("media-job", id, changed);
        });
    }
    private void cleanup() {
        try {
            long now = System.currentTimeMillis();
            for (int page = 1; !closed; page++) {
                var batch = documents.findAll("media-asset", page, 100);
                if (batch.isEmpty()) break;
                boolean removed = false;
                for (var item : batch) if (item.get("expiresAt") instanceof Number expiry && expiry.longValue() <= now) {
                    String key = String.valueOf(item.get("id"));
                    framework.files(QqbotAutomationPlugin.CODE).delete(key); documents.delete("media-asset", key); removed = true;
                }
                if (removed) page--;
                else if (batch.size() < 100) break;
            }
        } catch (RuntimeException error) { LOG.warning("[QQ 群自动化] 媒体回收失败，稍后重试：" + safeError(error)); }
    }
    private static Map<String, Object> replyTo(PluginEvent event) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (event.nativeData() instanceof Map<?, ?> data) for (String key : List.of("message_scene", "msg_id", "message_id", "event_id", "interaction_id")) {
            Object value = data.get(key); if (value != null && !String.valueOf(value).isBlank()) result.put(key, String.valueOf(value));
        }
        if (event.messageId() != null && !event.messageId().isBlank()) result.putIfAbsent("message_id", event.messageId());
        return Map.copyOf(result);
    }
    private static String errorLocation(Throwable error) {
        while (error.getCause() != null && error.getCause() != error) error = error.getCause();
        return Arrays.stream(error.getStackTrace()).limit(6).map(StackTraceElement::toString).collect(java.util.stream.Collectors.joining(" → "));
    }
    private static String safeError(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        String text = (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()).replaceAll("https?://\\S+", "[媒体地址]");
        return text.substring(0, Math.min(240, text.length()));
    }
    private void checkOpen() { if (closed || Thread.currentThread().isInterrupted()) throw new IllegalStateException("媒体任务已取消"); }
    private static void deleteTree(Path directory) {
        try (var paths = Files.walk(directory)) { for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); }
        catch (Exception error) { LOG.warning("[QQ 群自动化] 临时媒体清理失败"); }
    }
    public synchronized void close() {
        if (closed) return;
        closed = true;
        cleaner.shutdownNow(); workers.shutdownNow();
        for (var work : active.values()) update(work.id, "CANCELLED", Map.of("error", "插件已停用"));
        recent.clear();
        try { http.close(); } catch (Exception ignored) { }
    }
    private record Target(String connectionId, String platform, String selfId, String channelId, Map<String, Object> referrer, boolean official) { }
    private record Work(String id, String url, Target target, long createdAt) { }
    private record Prepared(String objectKey, String filename, PluginMessageContent.Type type) { }
}
