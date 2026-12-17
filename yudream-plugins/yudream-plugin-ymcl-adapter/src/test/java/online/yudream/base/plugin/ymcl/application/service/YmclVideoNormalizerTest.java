package online.yudream.base.plugin.ymcl.application.service;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class YmclVideoNormalizerTest {

	private static byte[] box(String type, byte[]... payload) {
		ByteArrayOutputStream body = new ByteArrayOutputStream();
		for (byte[] part : payload) body.writeBytes(part);
		ByteBuffer out = ByteBuffer.allocate(8 + body.size());
		out.putInt(8 + body.size()).put(type.getBytes(StandardCharsets.ISO_8859_1)).put(body.toByteArray());
		return out.array();
	}

	private static byte[] ints(int... values) {
		ByteBuffer out = ByteBuffer.allocate(values.length * 4);
		for (int value : values) out.putInt(value);
		return out.array();
	}

	/** 30 fps（timescale 30000，delta 1000），frames 帧，关键帧样本号（1 起）keys。 */
	private static byte[] mp4(int frames, int... keys) {
		byte[] hdlr = box("hdlr", ints(0, 0), "vide".getBytes(StandardCharsets.ISO_8859_1), ints(0, 0, 0));
		byte[] mdhd = box("mdhd", ints(0, 0, 0, 30000, frames * 1000, 0));
		byte[] stts = box("stts", ints(0, 1, frames, 1000));
		int[] stssBody = new int[keys.length + 2];
		stssBody[1] = keys.length;
		System.arraycopy(keys, 0, stssBody, 2, keys.length);
		byte[] stbl = box("stbl", stts, box("stss", ints(stssBody)));
		byte[] trak = box("trak", box("mdia", mdhd, hdlr, box("minf", stbl)));
		return concat(box("ftyp", "isom".getBytes(StandardCharsets.ISO_8859_1), ints(0)), box("moov", trak));
	}

	private static byte[] concat(byte[] a, byte[] b) {
		byte[] out = new byte[a.length + b.length];
		System.arraycopy(a, 0, out, 0, a.length);
		System.arraycopy(b, 0, out, a.length, b.length);
		return out;
	}

	@Test
	void singleKeyframeIsWholeDuration() {
		assertEquals(18.0, YmclVideoNormalizer.maxKeyframeGapSeconds(mp4(540, 1)), 1e-9);
	}

	@Test
	void keyframeEveryTwoSeconds() {
		assertEquals(2.0, YmclVideoNormalizer.maxKeyframeGapSeconds(mp4(540, 1, 61, 121, 181, 241, 301, 361, 421, 481)), 1e-9);
	}

	@Test
	void unparseableReturnsNull() {
		assertNull(YmclVideoNormalizer.maxKeyframeGapSeconds("not a video".getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	void withoutFfmpegKeepsFileAndWarnsOnSparseKeyframes() {
		YmclVideoNormalizer none = new YmclVideoNormalizer("/nonexistent/ffmpeg", "/nonexistent/ffprobe");
		byte[] sparse = mp4(540, 1);
		var result = none.normalize(sparse, "mp4");
		assertSame(sparse, result.bytes());
		assertFalse(result.transcoded());
		assertNotNull(result.warning());
		assertTrue(result.warning().contains("18.0 秒"), result.warning());
		assertNull(none.normalize(mp4(540, 1, 61, 121, 181, 241, 301, 361, 421, 481), "mp4").warning());
	}

	@Test
	void ffmpegTranscodesSparseAndKeepsCompliant() throws Exception {
		YmclVideoNormalizer real = new YmclVideoNormalizer();
		Assumptions.assumeTrue(real.toolsAvailable(), "ffmpeg not installed");
		Path dir = Files.createTempDirectory("ymcl-video-test");
		Path sparse = dir.resolve("sparse.mp4");
		Process p = new ProcessBuilder(List.of("ffmpeg", "-nostdin", "-y", "-v", "error", "-f", "lavfi", "-i",
				"testsrc=size=320x180:rate=30:duration=6", "-c:v", "libx264", "-profile:v", "high", "-pix_fmt", "yuv420p", "-g", "999",
				"-keyint_min", "999", "-sc_threshold", "0", sparse.toString())).redirectErrorStream(true).start();
		assertTrue(p.waitFor(120, TimeUnit.SECONDS));
		assertEquals(0, p.exitValue());
		byte[] input = Files.readAllBytes(sparse);
		assertTrue(YmclVideoNormalizer.maxKeyframeGapSeconds(input) > 5.0);
		var first = real.normalize(input, "mp4");
		assertTrue(first.transcoded());
		assertNull(first.warning());
		assertTrue(YmclVideoNormalizer.maxKeyframeGapSeconds(first.bytes()) <= 2.01);
		var second = real.normalize(first.bytes(), "mp4");
		assertFalse(second.transcoded(), "already-normalised video must not be re-encoded");
		assertSame(first.bytes(), second.bytes());
	}
}
