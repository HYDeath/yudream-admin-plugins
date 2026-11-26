package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.messaging.*;
import online.yudream.base.plugin.spi.system.media.*;
import online.yudream.base.plugin.spi.system.preview.PluginFilePreviewService;
import online.yudream.base.plugin.spi.system.render.*;
import online.yudream.base.plugin.spi.system.storage.*;
import online.yudream.plugin.qqbotautomation.application.dto.*;
import online.yudream.plugin.qqbotautomation.infrastructure.media.*;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class MediaJobServiceTest {
    @Test void officialLargeFilePassesMp4NameWithoutLosingHistorySegments() throws Exception {
        var docs = new Documents(); var raw = new CopyOnWriteArrayList<Map<String, Object>>();
        var framework = framework(new CopyOnWriteArrayList<>(), new AtomicLong(), false, new PluginMediaService() {}, payload -> {
            raw.add(payload); return CompletableFuture.completedFuture(Map.of("id", "sent-file"));
        });
        try (var service = new MediaJobService(policies(docs), docs, framework, resolver(new AtomicReference<>(), 31_000_000), () -> {})) {
            String id = service.startTest(testRequest());
            await(() -> "COMPLETED".equals(service.find(id).get("status")));
            assertEquals(1, raw.size()); assertEquals(7, raw.getFirst().get("msg_type"));
            assertEquals(Map.of("file_type", 4, "url", "https://preview.test/signed", "file_name", "测试视频-1.mp4"), raw.getFirst().get("media"));
            assertEquals(List.of(Map.of("type", "file", "data", Map.of("uri", "https://preview.test/signed"))), raw.getFirst().get("message"));
        }
    }
    @Test void rendersTenCommentsAndSendsOneImageAfterVideo() throws Exception {
        var docs = new Documents(); var sent = new CopyOnWriteArrayList<PluginMessageRequest>(); var html = new AtomicReference<String>();
        var renderer = proxy(PluginRenderService.class, (p, m, a) -> {
            assertEquals("html", m.getName()); assertEquals("#comments-card", a[1]); assertEquals(1, sent.size());
            html.set((String) a[0]); return CompletableFuture.completedFuture(new PluginRenderedImage("image/png", new byte[24], 900, 1800));
        });
        var resolver = withComments(resolver(new AtomicReference<>(), 24), post -> java.util.stream.IntStream.range(0, 15)
                .mapToObj(i -> new MediaResolver.Comment("用户" + i, "<script>评论" + i + "</script>", i)).toList());
        try (var service = new MediaJobService(policies(docs), docs, withRenderer(framework(sent, new AtomicLong(), false, new PluginMediaService() {}), renderer), resolver, () -> {})) {
            String id = service.startTest(testRequest()); await(() -> "COMPLETED".equals(service.find(id).get("status")));
            assertEquals(List.of(PluginMessageContent.Type.VIDEO, PluginMessageContent.Type.IMAGE), sent.stream().map(r -> r.content().type()).toList());
            assertEquals(10, service.find(id).get("commentCount")); assertEquals(true, service.find(id).get("commentSent"));
            assertEquals(1, service.find(id).get("sentCount")); assertEquals(2, docs.count("media-asset"));
            assertTrue(html.get().contains("&lt;script&gt;")); assertFalse(html.get().contains("<script>"));
        }
    }
    @Test void commentFetchAndRenderFailuresPreserveSuccessfulMediaWithoutRetry() throws Exception {
        for (boolean fetchFails : List.of(true, false)) {
            var docs = new Documents(); var sent = new CopyOnWriteArrayList<PluginMessageRequest>();
            var renderer = proxy(PluginRenderService.class, (p, m, a) -> CompletableFuture.failedFuture(new IllegalStateException("渲染服务不可用")));
            var resolver = withComments(resolver(new AtomicReference<>(), 24), post -> {
                if (fetchFails) throw new IllegalStateException("平台评论不可用");
                return List.of(new MediaResolver.Comment("用户", "文字评论", 1));
            });
            try (var service = new MediaJobService(policies(docs), docs, withRenderer(framework(sent, new AtomicLong(), false, new PluginMediaService() {}), renderer), resolver, () -> {})) {
                String id = service.startTest(testRequest()); await(() -> "COMPLETED".equals(service.find(id).get("status")));
                assertEquals(1, sent.size()); assertEquals(false, service.find(id).get("commentSent"));
                assertTrue(service.find(id).get("commentError").toString().contains(fetchFails ? "平台评论不可用" : "渲染服务不可用"));
            }
        }
    }
    @Test void officialCommentImageRequiresItsOwnReceiptAndKeepsReplyContext() throws Exception {
        var docs = new Documents(); var raw = new CopyOnWriteArrayList<Map<String, Object>>();
        var base = framework(new CopyOnWriteArrayList<>(), new AtomicLong(), false, new PluginMediaService() {}, payload -> {
            raw.add(payload); return CompletableFuture.completedFuture(raw.size() == 1 ? Map.of("id", "sent-video") : Map.of("message_id", "incoming"));
        });
        var renderer = proxy(PluginRenderService.class, (p, m, a) -> CompletableFuture.completedFuture(new PluginRenderedImage("image/png", new byte[24], 900, 900)));
        try (var service = new MediaJobService(policies(docs), docs, withRenderer(base, renderer), withComments(resolver(new AtomicReference<>(), 24), post -> List.of(new MediaResolver.Comment("用户", "评论", 0))), () -> {})) {
            service.handle(passiveEvent()); await(() -> service.total() == 1 && "COMPLETED".equals(service.page(1, 10).getFirst().get("status")));
            assertEquals(2, raw.size()); assertEquals("incoming", raw.getLast().get("msg_id"));
            assertEquals(List.of(Map.of("type", "image", "data", Map.of("uri", "https://preview.test/signed"))), raw.getLast().get("message"));
            assertEquals(false, service.page(1, 10).getFirst().get("commentSent"));
            assertTrue(service.page(1, 10).getFirst().get("commentError").toString().contains("未返回发送回执"));
        }
    }
    @Test void fivePassiveImagesDoNotAttemptSixthReplyOrDropOriginalImages() throws Exception {
        var docs = new Documents(); var calls = new AtomicLong();
        var base = framework(new CopyOnWriteArrayList<>(), new AtomicLong(), false, new PluginMediaService() {}, payload -> {
            calls.incrementAndGet(); return CompletableFuture.completedFuture(Map.of("id", "sent-image"));
        });
        var resolver = new MediaResolver() {
            public Post resolve(String url) { return new Post("五张图片", Collections.nCopies(5, new Asset("https://p26.douyinpic.com/image", "image/jpeg", "")), ""); }
            public Download download(Asset asset, Path target) { try { Files.write(target, new byte[24]); return new Download(target, "image/jpeg"); } catch (Exception e) { throw new IllegalStateException(e); } }
            public List<Comment> comments(Post post) { throw new AssertionError("没有剩余额度，不应额外读取评论"); }
        };
        try (var service = new MediaJobService(policies(docs), docs, base, resolver, () -> {})) {
            service.handle(passiveEvent()); await(() -> service.total() == 1 && "COMPLETED".equals(service.page(1, 10).getFirst().get("status")));
            assertEquals(5, calls.get()); assertTrue(service.page(1, 10).getFirst().get("commentError").toString().contains("5 次"));
        }
    }
    @Test void shutdownCancelsPendingCommentRender() throws Exception {
        var docs = new Documents(); var sent = new CopyOnWriteArrayList<PluginMessageRequest>(); var began = new CountDownLatch(1);
        var pending = new CompletableFuture<PluginRenderedImage>();
        var renderer = proxy(PluginRenderService.class, (p, m, a) -> { began.countDown(); return pending; });
        var service = new MediaJobService(policies(docs), docs, withRenderer(framework(sent, new AtomicLong(), false, new PluginMediaService() {}), renderer),
                withComments(resolver(new AtomicReference<>(), 24), post -> List.of(new MediaResolver.Comment("用户", "评论", 1))), () -> {});
        try {
            String id = service.startTest(testRequest()); assertTrue(began.await(2, TimeUnit.SECONDS)); service.close();
            await(() -> "CANCELLED".equals(service.find(id).get("status")) && pending.isCancelled()); assertEquals(1, sent.size());
        } finally { service.close(); }
    }
    private MediaJobTestRequest testRequest() { return new MediaJobTestRequest("connection-a", "group-a", "https://v.douyin.com/example/"); }
    private PluginEvent passiveEvent() { return new PluginEvent("1", "message_receive", "qq", "openid", "group-a", "https://v.douyin.com/example/", null, null, Map.of(),
            null, Map.of("message_scene", "group", "msg_id", "incoming"), "connection-a", "bot", "incoming"); }
    private MediaResolver withComments(MediaResolver delegate, java.util.function.Function<MediaResolver.Post, List<MediaResolver.Comment>> fetch) {
        return new MediaResolver() {
            public Post resolve(String url) { return delegate.resolve(url); }
            public Download download(Asset asset, Path target) { return delegate.download(asset, target); }
            public List<Comment> comments(Post post) { return fetch.apply(post); }
        };
    }
    private FrameworkServices withRenderer(FrameworkServices base, PluginRenderService renderer) {
        return proxy(FrameworkServices.class, (p, m, a) -> m.getName().equals("render") ? renderer : m.invoke(base, a));
    }

    @Test void sendsCompressedVideoThroughSystemFileStoreAndPreservesReplyContext() throws Exception {
        var docs = new Documents(); var policies = policies(docs); var requests = new CopyOnWriteArrayList<PluginMessageRequest>();
        var downloaded = new AtomicReference<Path>(); var uploaded = new AtomicLong();
        var compressionRequest = new AtomicReference<PluginVideoCompressionRequest>();
        PluginMediaService processor = new PluginMediaService() {
            public PluginVideoCompressionResult compressVideo(PluginVideoCompressionRequest request) {
                compressionRequest.set(request);
                return new PluginVideoCompressionResult(request.outputObjectKey(), 31_000_000, 24, true, true, "COMPRESSED", "已压缩");
            }
        };
        try (var service = new MediaJobService(policies, docs, framework(requests, uploaded, false, processor), resolver(downloaded, 31_000_000), () -> {})) {
            var event = new PluginEvent("1", "message_receive", "milky", "openid", "group-a", "https://v.douyin.com/example/", null, null, Map.of(),
                    null, Map.of("message_scene", "group", "msg_id", "incoming"), "connection-a", "bot", "incoming");
            service.handle(event); service.handle(event);
            await(() -> service.total() == 1 && "COMPLETED".equals(service.page(1, 10).getFirst().get("status")));
            assertEquals(1, requests.size());
            assertEquals(PluginMessageContent.Type.VIDEO, requests.getFirst().content().type());
            assertEquals("https://preview.test/signed", requests.getFirst().content().content());
            assertEquals("incoming", requests.getFirst().content().referrer().get("msg_id"));
            assertEquals("group", requests.getFirst().content().referrer().get("message_scene"));
            assertTrue(requests.getFirst().content().attachments().isEmpty());
            assertEquals(31_000_000, uploaded.get());
            assertEquals(28_000_000, compressionRequest.get().targetBytes());
            assertNotEquals(compressionRequest.get().sourceObjectKey(), compressionRequest.get().outputObjectKey());
            assertEquals(2, docs.count("media-asset"));
            assertEquals(24L, service.page(1, 10).getFirst().get("deliveredBytes"));
            await(() -> !Files.exists(downloaded.get()));
        }
    }
    @Test void sendsFileWhenCompressionCannotReachLimitAndRecordsReason() throws Exception {
        var docs = new Documents(); var requests = new CopyOnWriteArrayList<PluginMessageRequest>();
        try (var service = new MediaJobService(policies(docs), docs, framework(requests, new AtomicLong(), false, new PluginMediaService() {}),
                resolver(new AtomicReference<>(), 31_000_000), () -> {})) {
            String id = service.startTest(new MediaJobTestRequest("connection-a", "group-a", "https://v.douyin.com/example/"));
            await(() -> "COMPLETED".equals(service.find(id).get("status")));
            assertEquals(PluginMessageContent.Type.FILE, requests.getFirst().content().type());
            assertEquals("https://preview.test/signed", requests.getFirst().content().content());
            assertTrue(requests.getFirst().content().attachments().isEmpty());
            assertTrue(service.find(id).get("note").toString().contains("媒体处理"));
            assertEquals("FILE", service.find(id).get("deliveryType"));
        }
    }
    @Test void sendsImageUriOnceWithoutAppendingDuplicateAttachment() throws Exception {
        var docs = new Documents(); var requests = new CopyOnWriteArrayList<PluginMessageRequest>();
        var image = new MediaResolver() {
            public Post resolve(String url) { return new Post("测试图片", List.of(new Asset("https://p26.douyinpic.com/image", "image/jpeg", "")), ""); }
            public Download download(Asset asset, Path target) {
                try { Files.write(target, new byte[24]); return new Download(target, "image/jpeg"); }
                catch (Exception error) { throw new IllegalStateException(error); }
            }
        };
        try (var service = new MediaJobService(policies(docs), docs, framework(requests, new AtomicLong(), false, new PluginMediaService() {}), image, () -> {})) {
            String id = service.startTest(new MediaJobTestRequest("connection-a", "group-a", "https://v.douyin.com/example/"));
            await(() -> "COMPLETED".equals(service.find(id).get("status")));
            assertEquals(1, requests.size());
            assertEquals(PluginMessageContent.Type.IMAGE, requests.getFirst().content().type());
            assertEquals("https://preview.test/signed", requests.getFirst().content().content());
            assertTrue(requests.getFirst().content().attachments().isEmpty());
        }
    }
    @Test void officialMediaKeepsNativeSegmentsReplyContextAndSendReceipt() throws Exception {
        var docs = new Documents(); var typed = new CopyOnWriteArrayList<PluginMessageRequest>();
        var nativeRequests = new CopyOnWriteArrayList<Map<String, Object>>();
        var framework = framework(typed, new AtomicLong(), false, new PluginMediaService() {}, payload -> {
            nativeRequests.add(payload);
            return CompletableFuture.completedFuture(Map.of("id", "official-sent"));
        });
        try (var service = new MediaJobService(policies(docs), docs, framework, resolver(new AtomicReference<>(), 24), () -> {})) {
            service.handle(new PluginEvent("1", "message_receive", "qq", "openid", "group-a", "https://v.douyin.com/example/", null, null, Map.of(),
                    null, Map.of("message_scene", "group", "msg_id", "incoming"), "connection-a", "bot", "incoming"));
            await(() -> service.total() == 1 && "COMPLETED".equals(service.page(1, 10).getFirst().get("status")));
            assertTrue(typed.isEmpty());
            assertEquals(1, nativeRequests.size());
            var payload = nativeRequests.getFirst();
            assertEquals("group-a", payload.get("group_id"));
            assertEquals("incoming", payload.get("msg_id"));
            assertEquals(List.of(Map.of("type", "video", "data", Map.of("uri", "https://preview.test/signed"))), payload.get("message"));
            assertEquals(1, service.page(1, 10).getFirst().get("sentCount"));
        }
    }
    @Test void officialMediaWithoutReceiptIsNotMarkedCompletedOrRetried() throws Exception {
        var docs = new Documents(); var typed = new CopyOnWriteArrayList<PluginMessageRequest>();
        var calls = new AtomicLong();
        var framework = framework(typed, new AtomicLong(), false, new PluginMediaService() {}, payload -> {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(Map.of("id", "", "message_seq", "incoming", "message_id", "incoming"));
        });
        try (var service = new MediaJobService(policies(docs), docs, framework, resolver(new AtomicReference<>(), 24), () -> {})) {
            String id = service.startTest(new MediaJobTestRequest("connection-a", "group-a", "https://v.douyin.com/example/"));
            await(() -> "SEND_FAILED".equals(service.find(id).get("status")));
            assertTrue(service.find(id).get("error").toString().contains("未返回发送回执"));
            assertEquals(1, calls.get());
            assertFalse(service.find(id).containsKey("sentCount"));
        }
    }
    @Test void failedOrDegradedDeliveryIsNotReportedCompleted() throws Exception {
        var docs = new Documents(); var requests = new CopyOnWriteArrayList<PluginMessageRequest>();
        try (var service = new MediaJobService(policies(docs), docs, framework(requests, new AtomicLong(), true, new PluginMediaService() {
                    public PluginVideoCompressionResult compressVideo(PluginVideoCompressionRequest r) { throw new AssertionError("小视频不应压缩"); }
                }), resolver(new AtomicReference<>(), 24), () -> {})) {
            String id = service.startTest(new MediaJobTestRequest("connection-a", "group-a", "https://v.douyin.com/example/"));
            await(() -> "SEND_FAILED".equals(service.find(id).get("status")));
            assertEquals(1, requests.size());
            assertThrows(IllegalArgumentException.class, () -> service.startTest(new MediaJobTestRequest("connection-a", "other-group", "https://v.douyin.com/example/")));
        }
    }
    @Test void shuttingDownCancelsProcessingAndDoesNotSend() throws Exception {
        var docs = new Documents(); var requests = new CopyOnWriteArrayList<PluginMessageRequest>();
        var began = new CountDownLatch(1);
        var blocking = new MediaResolver() {
            public Post resolve(String url) { began.countDown(); try { new CountDownLatch(1).await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } throw new IllegalStateException("cancelled"); }
            public Download download(Asset asset, Path target) { throw new AssertionError(); }
        };
        var service = new MediaJobService(policies(docs), docs, framework(requests, new AtomicLong(), false, new PluginMediaService() {}), blocking, () -> {});
        String id = service.startTest(new MediaJobTestRequest("connection-a", "group-a", "https://v.douyin.com/example/"));
        assertTrue(began.await(2, TimeUnit.SECONDS));
        service.close();
        await(() -> "CANCELLED".equals(service.find(id).get("status")));
        assertTrue(requests.isEmpty());
        assertThrows(IllegalStateException.class, () -> service.startTest(new MediaJobTestRequest("connection-a", "group-a", "https://v.douyin.com/example/")));
    }
    private AutomationPolicyService policies(Documents docs) {
        var service = new AutomationPolicyService(docs);
        service.saveDefaults(new AutomationPolicy("connection-a", "", true, true, "deprecated endpoint ignored", false, List.of(), List.of(), false, true, "", ""));
        return service;
    }
    private MediaResolver resolver(AtomicReference<Path> downloaded, long size) {
        return new MediaResolver() {
            public Post resolve(String url) { return new Post("测试视频", List.of(new Asset("https://cdn.bilivideo.com/test", "video/mp4", "")), ""); }
            public Download download(Asset asset, Path target) {
                try {
                    try (var file = new java.io.RandomAccessFile(target.toFile(), "rw")) { file.setLength(size); }
                    downloaded.set(target); return new Download(target, "video/mp4");
                }
                catch (Exception error) { throw new IllegalStateException(error); }
            }
        };
    }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler action) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, action);
    }
    private FrameworkServices framework(List<PluginMessageRequest> sent, AtomicLong uploaded, boolean degraded, PluginMediaService media) {
        return framework(sent, uploaded, degraded, media, null);
    }
    private FrameworkServices framework(List<PluginMessageRequest> sent, AtomicLong uploaded, boolean degraded, PluginMediaService media,
                                        java.util.function.Function<Map<String, Object>, CompletionStage<Map<String, Object>>> raw) {
        var messaging = proxy(PluginMessagingService.class, (proxy, method, args) -> switch (method.getName()) {
            case "connections" -> List.of(new PluginMessagingConnection("connection-a", "QQ", "milky", "bot", raw == null ? "milky" : "official"));
            case "groups" -> List.of(new PluginMessagingGroup("group-a", "测试群"));
            case "send" -> { sent.add((PluginMessageRequest) args[0]); yield CompletableFuture.completedFuture(new PluginMessageResult(List.of("sent"), false, degraded)); }
            default -> null;
        });
        var messagingRaw = proxy(PluginMessagingRawService.class, (proxy, method, args) -> {
            assertNotNull(raw, "普通 Milky 媒体使用类型化消息入口");
            assertEquals("connection-a", args[0]);
            assertEquals("send_group_message", args[1]);
            @SuppressWarnings("unchecked") var payload = (Map<String, Object>) args[2];
            return raw.apply(payload);
        });
        var files = proxy(PluginFileStore.class, (proxy, method, args) -> {
            if (method.getName().equals("put")) { uploaded.set(((java.io.InputStream)args[1]).transferTo(java.io.OutputStream.nullOutputStream())); return args[0]; } return null;
        });
        var previews = proxy(PluginFilePreviewService.class, (proxy, method, args) -> "https://preview.test/signed");
        return proxy(FrameworkServices.class, (proxy, method, args) -> switch (method.getName()) {
            case "media" -> media; case "messaging" -> messaging; case "messagingRaw" -> messagingRaw;
            case "files" -> files; case "filePreview" -> previews; default -> null;
        });
    }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(condition.getAsBoolean(), "等待媒体任务结束超时");
    }
    private static class Documents implements PluginDocumentStore {
        final Map<String, Map<String, Object>> records = new LinkedHashMap<>();
        public synchronized Map<String,Object> save(String c, String id, Map<String,Object> doc) { var value = new LinkedHashMap<>(doc); records.put(c + ":" + id, value); return value; }
        public synchronized Optional<Map<String,Object>> findById(String c, String id) { return Optional.ofNullable(records.get(c + ":" + id)).map(LinkedHashMap::new); }
        public synchronized List<Map<String,Object>> findAll(String c, int p, int s) { return records.entrySet().stream().filter(e -> e.getKey().startsWith(c + ":")).map(Map.Entry::getValue).skip((long)(p-1)*s).limit(s).map(v -> (Map<String,Object>)new LinkedHashMap<>(v)).toList(); }
        public synchronized List<Map<String,Object>> findByField(String c, String f, Object v, int p, int s) { return findAll(c, 1, Integer.MAX_VALUE).stream().filter(d -> Objects.equals(d.get(f),v)).skip((long)(p-1)*s).limit(s).toList(); }
        public synchronized long count(String c) { return records.keySet().stream().filter(k -> k.startsWith(c + ":")).count(); }
        public synchronized void delete(String c, String id) { records.remove(c + ":" + id); }
    }
}
