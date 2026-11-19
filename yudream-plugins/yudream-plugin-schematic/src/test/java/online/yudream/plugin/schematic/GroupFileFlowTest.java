package online.yudream.plugin.schematic;

import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.messaging.*;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import online.yudream.plugin.schematic.application.SchematicJobs;
import online.yudream.plugin.schematic.interfaces.SchematicMessages;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import static org.junit.jupiter.api.Assertions.*;

class GroupFileFlowTest {
    @Test void textAndLogFilesNeverCheckProjectionPermissionsDownloadOrReply() throws Exception {
        var unexpectedCalls = new AtomicInteger(); var downloads = new AtomicInteger();
        var context = proxy(PluginContext.class, (method, args) -> { unexpectedCalls.incrementAndGet(); throw new AssertionError("Unexpected plugin call: " + method); });
        try (var jobs = new SchematicJobs(new JobsTest.Documents(), new JobsTest.Files(), model -> new byte[]{1});
             var handler = new SchematicMessages(context, jobs, new online.yudream.plugin.schematic.application.SchematicAdmission(context),
                     url -> { downloads.incrementAndGet(); throw new AssertionError("Text files must not be downloaded by schematic"); })) {
            for (String name : List.of("crash-2026-11-18_17.59.35-client.txt", "latest.log", "hs_err_pid84844.log", "CRASH.TXT", "notes.txt", "report.pdf"))
                handler.onMessage(fileEvent(name));
            drain(handler);
            assertEquals(0, unexpectedCalls.get()); assertEquals(0, downloads.get());
            assertEquals(0L, jobs.page("", true, 1, 12).get("total"));
        }
    }

    @Test void unnamedNonProjectionContentIsSilentBeforeAnyIdentityOrApprovalLookup() throws Exception {
        // A newline has the same first byte as NBT's Compound tag; a magic-byte check is insufficient.
        for (byte[] body : List.of("---- Minecraft Crash Report ----\nMinecraft Version: 1.21.1\n".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                "\nMinecraft Version: 1.21.1\n".getBytes(java.nio.charset.StandardCharsets.UTF_8), new byte[]{10, 0, 0, 0})) {
            var calls = new AtomicInteger(); var downloads = new AtomicInteger();
            var context = proxy(PluginContext.class, (method, args) -> { calls.incrementAndGet(); throw new AssertionError("Not a projection: " + method); });
            try (var jobs = new SchematicJobs(new JobsTest.Documents(), new JobsTest.Files(), model -> new byte[]{1});
                 var handler = new SchematicMessages(context, jobs, new online.yudream.plugin.schematic.application.SchematicAdmission(context),
                         url -> { downloads.incrementAndGet(); return body; })) {
                handler.onMessage(fileEvent("投影")); drain(handler);
                assertEquals(1, downloads.get()); assertEquals(0, calls.get());
            }
        }
    }

    @Test void genuineProjectionFilesKeepRegistrationApprovalForNamedAndUnnamedAttachments() throws Exception {
        for (String name : List.of("house.nbt", "house.litematic", "投影")) {
            var outgoing = new CopyOnWriteArrayList<PluginMessageRequest>(); var downloads = new AtomicInteger();
            var users = proxy(PluginUserService.class, (method, args) -> Optional.empty());
            var messaging = proxy(PluginMessagingService.class, (method, args) -> {
                outgoing.add((PluginMessageRequest) args[0]);
                return CompletableFuture.completedFuture(new PluginMessageResult(List.of("reply"), false, false));
            });
            var framework = proxy(FrameworkServices.class, (method, args) -> switch (method) { case "users" -> users; case "messaging" -> messaging; default -> throw new AssertionError(method); });
            var context = proxy(PluginContext.class, (method, args) -> framework);
            try (var jobs = new SchematicJobs(new JobsTest.Documents(), new JobsTest.Files(), model -> new byte[]{1});
                 var handler = new SchematicMessages(context, jobs, new online.yudream.plugin.schematic.application.SchematicAdmission(SchematicAdmissionTest.noRecord()),
                         url -> { downloads.incrementAndGet(); return NbtFixtures.structure(); })) {
                handler.onMessage(fileEvent(name)); drain(handler);
                assertEquals(1, outgoing.size());
                assertEquals(online.yudream.plugin.schematic.application.SchematicAdmission.REJECTED_MESSAGE, outgoing.getFirst().content().content());
                assertEquals(name.equals("投影") ? 1 : 0, downloads.get());
                assertEquals(0L, jobs.page("", true, 1, 12).get("total"));
            }
        }
    }

    private static PluginEvent fileEvent(String name) {
        return new PluginEvent("text-event", "message_receive", "milky", "777", "123456", "", null, null, Map.of(), "message_receive",
                Map.of("segments", List.of(Map.of("type", "file", "data", Map.of("file_name", name, "url", "https://files.qq.com/fixture")))), "connection-1", "888", "text-event");
    }
    private static void drain(SchematicMessages handler) throws Exception {
        var field = SchematicMessages.class.getDeclaredField("downloads"); field.setAccessible(true);
        ((ExecutorService) field.get(handler)).submit(() -> { }).get(5, TimeUnit.SECONDS);
    }

    @Test void groupFileResolvesDownloadRendersRepliesAndDeduplicatesTheEvent() throws Exception {
        var outgoing = new CopyOnWriteArrayList<PluginMessageRequest>(); var replied = new CountDownLatch(1);
        var calls = new AtomicInteger(); var downloads = new AtomicInteger();
        var messaging = proxy(PluginMessagingService.class, (method, args) -> {
            var request = (PluginMessageRequest) args[0]; outgoing.add(request);
            if (request.content().type() == PluginMessageContent.Type.TEXT) replied.countDown();
            return CompletableFuture.completedFuture(new PluginMessageResult(List.of("reply"), false, false));
        });
        PluginMessagingRawService raw = (connection, method, payload) -> {
            calls.incrementAndGet(); assertEquals("get_group_file_download_url", method); assertEquals("123456", payload.get("group_id"));
            assertEquals("file-1", payload.get("file_id")); return CompletableFuture.completedFuture(Map.of("download_url", "https://files.qq.com/fixture"));
        };
        var users = proxy(PluginUserService.class, (method, args) -> method.equals("findByMessagingIdentity")
                ? Optional.of(new online.yudream.base.plugin.spi.system.user.PluginUserProfile(1L, "bound", "已绑定", null, null, "777", null, null))
                : Optional.empty());
        var framework = proxy(FrameworkServices.class, (method, args) -> switch (method) { case "messaging" -> messaging; case "messagingRaw" -> raw; case "users" -> users; default -> throw new UnsupportedOperationException(method); });
        var context = proxy(PluginContext.class, (method, args) -> framework);
        var documents = new JobsTest.Documents();
        try (var jobs = new SchematicJobs(documents, new JobsTest.Files(), model -> new byte[]{1,2,3});
             var handler = new SchematicMessages(context, jobs, new online.yudream.plugin.schematic.application.SchematicAdmission(approvedContext()), url -> { downloads.incrementAndGet(); assertEquals("https://files.qq.com/fixture",url); return NbtFixtures.structure(); })) {
            var event = event(Map.of()); handler.onMessage(event); handler.onMessage(event);
            assertTrue(replied.await(5, TimeUnit.SECONDS)); assertEquals(1, calls.get()); assertEquals(1, downloads.get()); assertEquals(2,outgoing.size());
            assertEquals(PluginMessageContent.Type.IMAGE, outgoing.getFirst().content().type());
            assertEquals("base64://AQID",outgoing.getFirst().content().content());
            assertTrue(outgoing.get(1).content().content().contains("工具箱分享码"));
            assertTrue(outgoing.get(1).content().content().contains("3839"));
            assertEquals("group",outgoing.getFirst().content().referrer().get("message_scene"));
            assertEquals("msg-1",outgoing.getFirst().content().referrer().get("msg_id"));
            assertEquals("READY", ((Map<?,?>)((List<?>)jobs.page("",true,1,12).get("records")).getFirst()).get("status"));
            handler.onMessage(event(Map.of("sandboxSessionId","sandbox-only")));
            assertEquals(1, downloads.get());
        }
    }
    private static PluginContext approvedContext() {
        return proxy(PluginContext.class, (method, args) -> switch (method) {
            case "service" -> Optional.of((online.yudream.base.plugin.registrationreview.api.RegistrationReviewApi) userId ->
                    Optional.of(new online.yudream.base.plugin.registrationreview.api.RegistrationReviewApi.Admission(userId, "approved", true, true, "quiz", 1)));
            default -> null;
        });
    }
    private static PluginEvent event(Map<String,Object> referrer) {
        return new PluginEvent("seq-1","message_receive","milky","777","123456","",null,null,referrer,"message_receive",Map.of("message_scene","group","msg_id","msg-1","segments",List.of(Map.of("type","file","data",Map.of("file_name","玩家随意命名且没有后缀","file_id","file-1")))),"connection-1","888","msg-1");
    }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, BiFunction<String,Object[],Object> action) { return (T) Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(instance,method,args)-> action.apply(method.getName(),args)); }
}
