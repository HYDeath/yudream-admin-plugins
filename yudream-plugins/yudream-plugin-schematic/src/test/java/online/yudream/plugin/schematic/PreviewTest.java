package online.yudream.plugin.schematic;
import online.yudream.plugin.schematic.application.SchematicParser;
import online.yudream.plugin.schematic.infrastructure.*;
import online.yudream.plugin.schematic.interfaces.SchematicMessages;
import org.junit.jupiter.api.Test;
import java.awt.image.BufferedImage;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewTest {
    @Test void officialNormalizedFileWithoutFilenameStillConverts() {
        var event = Map.of("segments",List.of(Map.of("type","file","data",Map.of("url","https://files.qq.com/anonymous"))));
        var files=SchematicMessages.attachments(event);
        assertEquals(1,files.size()); assertEquals("投影",files.getFirst().name());
    }
    @Test void acceptsOfficialNormalizedFileWithoutFilename() {
        var file = SchematicMessages.attachments(Map.of("segments",List.of(Map.of("type","file","data",Map.of("url","https://files.qq.com/file"))))).getFirst();
        assertEquals("投影",file.name()); assertEquals("https://files.qq.com/file",file.url());
    }

    @Test void complexSurfaceCoarsensOnlyThePreview() {
        var blocks = new java.util.ArrayList<online.yudream.plugin.schematic.domain.Schematic.Block>();
        for(int x=0;x<32;x++)for(int y=0;y<32;y++)for(int z=0;z<32;z++)if((x+y+z)%2==0)blocks.add(new online.yudream.plugin.schematic.domain.Schematic.Block(x,y,z,NbtFixtures.mc("stone")));
        var model = new online.yudream.plugin.schematic.domain.Schematic("surface","author",0,5,3839,32,32,32,32768,blocks,Map.of());
        String svg = new IsometricScene().svg(model,false);
        assertTrue(svg.contains("data-voxel-step=\"2\"")); assertTrue(svg.length()<1_900_000); assertEquals(16384,model.blocks().size());
    }
    @Test void alphaRecoveryPreservesOpaqueWhiteBlackAndSemitransparentEdges() {
        var black = new BufferedImage(4, 1, BufferedImage.TYPE_INT_RGB); var white = new BufferedImage(4, 1, BufferedImage.TYPE_INT_RGB);
        black.setRGB(0, 0, 0); white.setRGB(0, 0, 0xffffff);
        black.setRGB(1, 0, 0xffffff); white.setRGB(1, 0, 0xffffff);
        black.setRGB(2, 0, 0); white.setRGB(2, 0, 0);
        black.setRGB(3, 0, 0x804020); white.setRGB(3, 0, 0xffbf9f);
        var png = BrowserPreview.unmatte(black, white);
        assertEquals(0, png.getRGB(0, 0) >>> 24); assertEquals(0xffffffff, png.getRGB(1, 0)); assertEquals(0xff000000, png.getRGB(2, 0)); assertEquals(128, png.getRGB(3, 0) >>> 24);
    }
    @Test void twoViewsAreDifferentAndUntrustedNamesNeverEnterHtml() throws Exception {
        var model = new SchematicParser().parse("<script>evil</script>.nbt", NbtFixtures.building());
        var scene = new IsometricScene(); String front = scene.svg(model, false), back = scene.svg(model, true);
        assertNotEquals(front, back); assertFalse(front.contains("script")); assertFalse(front.contains("http://evil")); assertTrue(front.contains("<path"));
    }
    @Test void recognizesMilkyFileSegmentsAndOfficialAttachmentsWithoutFetchingChatUrls() {
        var milky = Map.of("segments", List.of(Map.of("type", "file", "data", Map.of("file_name", "建筑.litematic", "file_id", "qq-file"))));
        assertEquals("qq-file", SchematicMessages.attachments(milky).getFirst().fileId());
        assertEquals("a.nbt", SchematicMessages.attachments(Map.of("attachments", List.of(Map.of("filename", "a.nbt", "url", "https://qq.com/file")))).getFirst().name());
        assertTrue(SchematicMessages.attachments(Map.of("content", "https://example.com/a.nbt")).isEmpty());
        assertTrue(SchematicMessages.attachments(Map.of("file_name", "a.exe", "url", "https://qq.com/file")).isEmpty());
        assertTrue(SchematicMessages.attachments(Map.of("segments",List.of(Map.of("type","image","data",Map.of("file_name","image.png","url","https://qq.com/file"))))).isEmpty());
    }
    @Test void logsCannotStealTheProjectionSlotAndQuotedAttachmentsAreIgnored() {
        for (String name : List.of("crash-2026-11-18_17.59.35-client.txt", "latest.log", "hs_err_pid84844.log", "CRASH.TXT", "notes.txt"))
            assertTrue(SchematicMessages.attachments(Map.of("segments", List.of(Map.of("type", "file", "data",
                    Map.of("file_name", name, "file_id", "log-file"))))).isEmpty(), name);
        var log = Map.of("filename", "latest.log", "url", "https://files.qq.com/log");
        var projection = Map.of("filename", "house.nbt", "url", "https://files.qq.com/projection");
        assertEquals("house.nbt", SchematicMessages.attachments(Map.of("attachments", List.of(log, projection))).getFirst().name());
        assertTrue(SchematicMessages.attachments(Map.of("segments", List.of(Map.of("type", "reply", "data",
                Map.of("attachments", List.of(projection)))), "history", List.of(projection))).isEmpty());
    }
    @Test void downloaderRejectsLocalUrlsAndNonQqOriginsBeforeConnecting() {
        try (var downloader = new QqFileDownload()) {
            for (String url : List.of("http://127.0.0.1/a.nbt", "file:///tmp/a.nbt", "https://qq.com.evil.test/a", "https://qq.com:8443/a", "http://[::1]/")) assertThrows(IllegalArgumentException.class, () -> downloader.download(url));
        }
    }
}
