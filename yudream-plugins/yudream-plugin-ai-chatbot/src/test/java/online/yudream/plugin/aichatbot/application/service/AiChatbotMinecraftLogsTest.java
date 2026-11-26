package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotMinecraftLogsTest {
    @Test void recognizesMinecraftCrashLatestAndNativeJvmReportsFromTheirContent() {
        var samples = Map.of(
                "crash-2026-11-18_17.59.35-client.txt", "---- Minecraft Crash Report ----\nDescription: Initializing game\njava.lang.RuntimeException: bad mod\nMinecraft Version: 1.21.1\n",
                "latest.log", "[17:59:35] [main/INFO]: Loading Minecraft 1.21.1 with Fabric Loader 0.16.10\n[17:59:36] [main/ERROR]: Mod dependency failed\n",
                "hs_err_pid84844.log", "# A fatal error has been detected by the Java Runtime Environment:\n# EXCEPTION_ACCESS_VIOLATION\n# Problematic frame: C [nvoglv64.dll+0x123]\nCommand Line: net.fabricmc.loader.impl.launch.knot.KnotClient\n");
        for (var sample : samples.entrySet()) {
            try (var remote = new StubRemote(sample.getValue().getBytes(StandardCharsets.UTF_8))) {
                var logs = new AiChatbotMinecraftLogs(remote);
                var event = file(sample.getKey(), 100, "https://cdn.example/log");
                assertTrue(logs.candidate(event));
                var prepared = logs.prepare(event);
                assertEquals(1, prepared.documents().size());
                assertEquals(sample.getKey(), prepared.documents().getFirst().name());
                assertTrue(prepared.prompt().contains("L1:"));
                assertEquals(1, remote.calls);
            }
        }
    }

    @Test void commonFilenamesAndGenericJavaCrashesNeverEstablishMinecraftIdentity() {
        for (String name : List.of("latest.log", "crash-2026-11-18_17.59.35-client.txt", "hs_err_pid84844.log", "notes.txt")) {
            try (var remote = new StubRemote(("# A fatal error has been detected by the Java Runtime Environment:\n"
                    + "# SIGSEGV\nCommand Line: com.example.accounting.Main\njava.lang.OutOfMemoryError: Java heap space\n").getBytes(StandardCharsets.UTF_8))) {
                var logs = new AiChatbotMinecraftLogs(remote);
                assertTrue(logs.candidate(file(name, 100, "https://cdn.example/log")));
                assertTrue(logs.prepare(file(name, 100, "https://cdn.example/log")).documents().isEmpty());
            }
        }
    }

    @Test void recognizesPastedMinecraftLogsAndSilentlyRejectsPythonTracebacks() {
        try (var remote = new StubRemote(new byte[0])) {
            var logs = new AiChatbotMinecraftLogs(remote);
            var minecraft = event("---- Minecraft Crash Report ----\nDescription: Rendering overlay\nCaused by: net.minecraft.ReportedException: missing texture\n", Map.of());
            assertTrue(logs.candidate(minecraft)); assertEquals(1, logs.prepare(minecraft).documents().size());
            var python = event("Traceback (most recent call last):\n  File \"server.py\", line 100, in start\nRuntimeError: cannot start another service\n", Map.of());
            assertTrue(logs.candidate(python)); assertTrue(logs.prepare(python).documents().isEmpty());
            assertEquals(0, remote.calls);
        }
    }

    @Test void duplicateAttachmentRepresentationsDownloadOnceAndLargeFilesAreSkippedBeforeDownload() {
        try (var remote = new StubRemote("Minecraft Version: 1.21.1\nCaused by: java.lang.IllegalStateException: example".getBytes(StandardCharsets.UTF_8))) {
            var logs = new AiChatbotMinecraftLogs(remote);
            var attachment = Map.of("file_name", "latest.log", "url", "https://cdn.example/log");
            var e = event("分析日志", Map.of("attachments", List.of(attachment), "segments", List.of(Map.of("type", "file", "data", attachment))));
            assertEquals(1, logs.prepare(e).documents().size()); assertEquals(1, remote.calls);
            assertTrue(logs.prepare(file("latest.log", AiChatbotRemoteClient.MAX_LOG_BYTES + 1L, "https://cdn.example/large")).documents().isEmpty());
            assertEquals(1, remote.calls);
        }
    }

    @Test void utf16ReportsDecodeAndBinaryFilesAreNeverAnalyzed() {
        byte[] body="Minecraft Version: 1.21.1\nCaused by: java.lang.RuntimeException: mod failed\n".getBytes(StandardCharsets.UTF_16LE);
        byte[] bom=new byte[body.length+2];bom[0]=(byte)0xff;bom[1]=(byte)0xfe;System.arraycopy(body,0,bom,2,body.length);
        try(var remote=new StubRemote(bom)) { assertEquals(1,new AiChatbotMinecraftLogs(remote).prepare(file("crash-client.txt",bom.length,"https://cdn.example/log")).documents().size()); }
        try(var remote=new StubRemote(new byte[]{'M','Z',0,0,12,1})) { assertTrue(new AiChatbotMinecraftLogs(remote).prepare(file("latest.log",6,"https://cdn.example/log")).documents().isEmpty()); }
    }

    @Test void excerptPreservesRootCauseAndOriginalLineNumbersWithBoundedSizeAndRedactedSecrets() {
        var lines = new ArrayList<String>();
        lines.add("[main/INFO]: Loading Minecraft 1.21.1 with Fabric Loader 0.16.10");
        lines.add("--accessToken do-not-share-token --clientToken another-private-token");
        lines.add("Authorization: Bearer bearer-private-value");
        lines.add("password=private-password-value");
        lines.add("GameDir: C:\\Users\\Alice\\.minecraft; auth https://login.example/callback?token=query-secret-value");
        for(int i=lines.size();i<9999;i++)lines.add("[main/INFO]: ordinary progress "+i);
        lines.add("Caused by: java.lang.NoClassDefFoundError: example/mod/Dependency");
        String excerpt=AiChatbotMinecraftLogs.excerpt(String.join("\n",lines));
        assertTrue(excerpt.length()<8000); assertTrue(excerpt.contains("L10000: Caused by:"));
        for(String secret:List.of("do-not-share-token","another-private-token","bearer-private-value","private-password-value","Alice","query-secret-value"))
            assertFalse(excerpt.contains(secret),secret);
        assertTrue(excerpt.contains(".minecraft")); assertTrue(excerpt.contains("省略"));
    }

    @Test void onlyCurrentAttachmentsAreReadAndTheFileLimitIsThree() {
        var list=new ArrayList<Map<String,Object>>();
        for(int i=0;i<5;i++)list.add(Map.of("filename","client-"+i+".log","url","https://cdn.example/"+i));
        assertEquals(3,AiChatbotMinecraftLogs.attachments(event("日志",Map.of("attachments",list))).size());
        try(var remote=new StubRemote(new byte[0])) {
            var logs=new AiChatbotMinecraftLogs(remote);
            assertFalse(logs.candidate(event("https://example/latest.log",Map.of())));
            assertFalse(logs.candidate(event("普通聊天消息",Map.of("attachments",List.of(Map.of("filename","image.png","url","https://cdn.example/image.png"))))));
        }
    }

    @Test void gamePathsKeepOnlyTheMinecraftRootAcrossPlatformsAndUriForms() {
        var examples = Map.ofEntries(
                Map.entry("C:\\Users\\Alice\\AppData\\Roaming\\.minecraft\\mods\\bad.jar", ".minecraft\\mods\\bad.jar"),
                Map.entry("D:\\Alice Smith\\(Family games)\\.minecraft\\logs\\latest.log", ".minecraft\\logs\\latest.log"),
                Map.entry("E:/Private/Chen/Minecraft/config/client.toml", "Minecraft/config/client.toml"),
                Map.entry("/home/alice/.minecraft/crash-reports/crash-client.txt", ".minecraft/crash-reports/crash-client.txt"),
                Map.entry("/Users/Alice/Library/Application Support/minecraft/logs/latest.log", "minecraft/logs/latest.log"),
                Map.entry("file:///C:/Users/Alice%20Smith/.minecraft/mods/bad.jar", ".minecraft/mods/bad.jar"),
                Map.entry("jar:file:/C:/Private/Alice/.minecraft/libraries/client.jar!/net/minecraft/Main.class", ".minecraft/libraries/client.jar!/net/minecraft/Main.class"),
                Map.entry("\\\\Alice-PC\\Alice\\Games\\.minecraft\\mods\\bad.jar", ".minecraft\\mods\\bad.jar"),
                Map.entry("\\\\?\\C:\\Users\\Alice\\.minecraft\\mods\\bad.jar", ".minecraft\\mods\\bad.jar"),
                Map.entry("%APPDATA%/.minecraft/config/test.json", ".minecraft/config/test.json"),
                Map.entry("~/.minecraft", ".minecraft"),
                Map.entry("C:\\.minecraft", ".minecraft"),
                Map.entry("D:\\Minecraft\\PrivateAlice\\.minecraft\\mods\\bad.jar", ".minecraft\\mods\\bad.jar"),
                Map.entry("D:/Minecraft/PrivateAlice/Minecraft/mods/bad.jar", "Minecraft/mods/bad.jar"),
                Map.entry("C:/PrivateAlice/.minecraft/assets/minecraft/textures/block/stone.png", ".minecraft/assets/minecraft/textures/block/stone.png"),
                Map.entry("'C:\\Users\\O'Brien\\.minecraft\\mods\\bad.jar'", "'.minecraft\\mods\\bad.jar'"));
        examples.forEach((source, expected) -> assertEquals(expected, AiChatbotMinecraftLogs.redact(source), source));
    }

    @Test void otherLocalPathsHideDrivesSharesAndUserDirectoriesButKeepDiagnosticFilenames() {
        String source = "Home: C:\\Users\\Alice\n"
                + "Driver: C:\\Users\\Alice\\Drivers\\nvoglv64.dll+0x123\n"
                + "Java: /home/alice/My JDK/bin/java\n"
                + "Library: /Users/Alice/Library/Java/libjvm.dylib\n"
                + "Native: \\\\Alice-PC\\Private Share\\Alice\\jvm.dll\n";
        String result = AiChatbotMinecraftLogs.redact(source);
        for (String privatePart : List.of("Alice", "alice", "C:", "Users", "home", "Private Share", "My JDK"))
            assertFalse(result.contains(privatePart), privatePart);
        for (String useful : List.of("nvoglv64.dll+0x123", "libjvm.dylib", "jvm.dll")) assertTrue(result.contains(useful), useful);
        assertEquals(source.lines().count(), result.lines().count());
        assertEquals(result, AiChatbotMinecraftLogs.redact(result));
    }

    @Test void multiplePathsAreIndependentAndRelativeEvidenceUrlsAndLineNumbersStayIntact() {
        String source = "L27: C:\\Alice\\.minecraft\\mods\\first.jar D:\\Bob\\.minecraft\\mods\\second.jar\n"
                + "L28: https://example.com/docs/minecraft/config\n"
                + "L29: Caused by: net.minecraft.ReportedException: .minecraft/mods/example.jar (Main.java:42)\n"
                + "L30: /home/alice/.minecraft/mods/one.jar /home/bob/.minecraft/mods/two.jar\n"
                + "L31: -Djava.library.path=/home/alice/natives:/home/bob/natives\n";
        String result = AiChatbotMinecraftLogs.redact(source);
        assertEquals("L27: .minecraft\\mods\\first.jar .minecraft\\mods\\second.jar\n"
                + "L28: https://example.com/docs/minecraft/config\n"
                + "L29: Caused by: net.minecraft.ReportedException: .minecraft/mods/example.jar (Main.java:42)\n"
                + "L30: .minecraft/mods/one.jar .minecraft/mods/two.jar\n"
                + "L31: -Djava.library.path=[本地路径已隐藏]:[本地路径已隐藏]\n", result);
        assertEquals(result, AiChatbotMinecraftLogs.redact(result));
    }

    @Test void oversizedPathComponentsCannotBypassRedactionOrOverflowTheRegexStack() {
        String source = "GameDir: C:\\PrivateAlice\\" + "x".repeat(100_000) + "\\.minecraft\\mods\\bad.jar\n";
        assertEquals("GameDir: .minecraft\\mods\\bad.jar\n", AiChatbotMinecraftLogs.redact(source));
    }

    @Test void quotedHistoricalAndNonFileSegmentsAreNeverDownloaded() {
        var file = Map.of("filename", "latest.log", "url", "https://cdn.example/old");
        var e = event("分析这条消息", Map.of("reply", Map.of("attachments", List.of(file)),
                "history", List.of(Map.of("attachments", List.of(file))),
                "segments", List.of(Map.of("type", "reply", "data", Map.of("attachments", List.of(file))),
                        Map.of("type", "text", "data", file))));
        assertTrue(AiChatbotMinecraftLogs.attachments(e).isEmpty());
        try (var remote = new StubRemote(new byte[0])) {
            var logs = new AiChatbotMinecraftLogs(remote);
            assertFalse(logs.candidate(e)); assertTrue(logs.prepare(e).documents().isEmpty());
            assertEquals(0, remote.calls);
        }
    }

    @Test void milkyFileIdResolvesViaPublishedMessagingApiAndOfficialUrlsNeedNoRawCall() {
        try (var remote = new StubRemote("Minecraft Version: 1.21.1\nCaused by: java.lang.IllegalStateException: example".getBytes(StandardCharsets.UTF_8))) {
            var calls = new ArrayList<Map<String,Object>>();
            var logs = new AiChatbotMinecraftLogs(remote, (connection, method, payload) -> {
                assertEquals("connection", connection); assertEquals("get_group_file_download_url", method);
                calls.add(payload);
                return java.util.concurrent.CompletableFuture.completedFuture(Map.of("data", Map.of("download_url", "https://cdn.example/log")));
            });
            var file = Map.of("file_name", "latest.log", "file_id", "qq-file-id", "file_size", 123);
            var e = event("", Map.of("message", List.of(Map.of("type", "file", "data", file))));
            assertTrue(logs.candidate(e)); assertEquals(1, logs.prepare(e).documents().size());
            assertEquals(Map.of("group_id", "group", "file_id", "qq-file-id"), calls.getFirst());
            assertEquals(1, logs.prepare(file("latest.log", 123, "//cdn.example/log")).documents().size());
            assertEquals(1, calls.size()); assertEquals(2, remote.calls);
        }
    }

    @Test void failedFileIdResolutionAndHtmlMasqueradingAsLogAreSilent() {
        try (var remote = new StubRemote("<!DOCTYPE html><html>Minecraft Version: 1.21.1</html>".getBytes(StandardCharsets.UTF_8))) {
            var logs = new AiChatbotMinecraftLogs(remote, (connection, method, payload) ->
                    java.util.concurrent.CompletableFuture.failedFuture(new IllegalArgumentException("expired")));
            var e = event("", Map.of("segments", List.of(Map.of("type", "file", "data",
                    Map.of("file_name", "latest.log", "file_id", "expired-id")))));
            assertTrue(logs.candidate(e)); assertTrue(logs.prepare(e).documents().isEmpty()); assertEquals(0, remote.calls);
            assertTrue(logs.prepare(file("latest.log", 100, "https://cdn.example/log")).documents().isEmpty());
        }
    }

    static PluginEvent file(String name,long size,String url) {return event("",Map.of("attachments",List.of(Map.of("filename",name,"size",size,"url",url))));}
    static PluginEvent event(String text,Object data) {return new PluginEvent("log-message","message_receive","milky","qq","group",text,null,null,Map.of(),"message_receive",data,"connection","bot","log-message");}
    private static class StubRemote extends AiChatbotRemoteClient {
        private final byte[] body; int calls;
        StubRemote(byte[] body){this.body=body;}
        @Override public byte[] logFile(String url){calls++;return body;}
    }
}
