package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.Documents;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.FileStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class YmclReleaseUploadsTest {
    private final Documents documents = new Documents();
    private final FileStore files = new FileStore();
    private final YmclReleaseUploads uploads = new YmclReleaseUploads(documents, files);

    @Test
    void resumesAfterReloadAndChecksOwnershipOrderRetriesAndFinalDigest() {
        byte[] bytes = new byte[YmclReleaseUploads.MAX_CHUNK_BYTES + 3];
        Arrays.fill(bytes, (byte) 7);
        String id = (String) uploads.begin(1L, "client.mrpack", bytes.length, YmclReleaseUploads.hash(bytes)).get("uploadId");
        assertThrows(IllegalArgumentException.class, () -> uploads.status(2L, id));
        assertThrows(IllegalArgumentException.class, () -> uploads.abort(2L, id));
        assertThrows(IllegalArgumentException.class, () -> uploads.read(2L, id));
        assertThrows(IllegalArgumentException.class, () -> uploads.chunk(1L, id, 1, new byte[3]));
        byte[] first = Arrays.copyOf(bytes, YmclReleaseUploads.MAX_CHUNK_BYTES);
        uploads.chunk(1L, id, 0, first);
        assertEquals(first.length, ((Number) uploads.chunk(1L, id, 0, first).get("receivedBytes")).intValue());
        assertThrows(IllegalArgumentException.class, () -> uploads.chunk(1L, id, 0, new byte[first.length]));
        assertThrows(IllegalArgumentException.class, () -> uploads.read(1L, id));
        var reloaded = new YmclReleaseUploads(documents, files);
        reloaded.chunk(1L, id, first.length, Arrays.copyOfRange(bytes, first.length, bytes.length));
        assertArrayEquals(bytes, reloaded.read(1L, id));
        reloaded.abort(1L, id);
        assertTrue(files.data.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> uploads.status(1L, id));
    }

    @Test
    void corruptIncompleteExpiredAndOversizedFilesCannotPublish() {
        assertThrows(IllegalArgumentException.class, () -> uploads.begin(1L, "../file", 1, "0".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> uploads.begin(1L, "file", (long) YmclReleaseUploads.MAX_FILE_BYTES + 1, "0".repeat(64)));
        String id = (String) uploads.begin(1L, "file", 3, "0".repeat(64)).get("uploadId");
        uploads.chunk(1L, id, 0, new byte[3]);
        assertThrows(IllegalArgumentException.class, () -> uploads.read(1L, id));
        var expired = new YmclReleaseUploads(documents, files,
                Clock.fixed(Instant.now().plusSeconds(86401), ZoneOffset.UTC));
        assertThrows(IllegalArgumentException.class, () -> expired.status(1L, id));
        assertTrue(files.data.isEmpty());
    }
}
