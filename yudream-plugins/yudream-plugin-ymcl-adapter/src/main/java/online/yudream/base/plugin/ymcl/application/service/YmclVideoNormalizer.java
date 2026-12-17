package online.yudream.base.plugin.ymcl.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 首页背景视频上传规整：关键帧过稀（如 18 秒只有 1 个 IDR）的视频在解码器重同步时会花屏到下一轮循环。
 * <ul>
 *   <li>有 ffmpeg：不合规（非 H.264 Main/Baseline、level &gt; 4.0、非 yuv420p、关键帧间隔 &gt; 2.5 秒、WebM）
 *       就按固定参数转成 2 秒一个关键帧、faststart 的 H.264 Main MP4；已合规的原样保存（重复上传不再二次压缩）。</li>
 *   <li>没有 ffmpeg：只检查 MP4 关键帧间隔，过长时原样保存并给出中文警告。</li>
 * </ul>
 */
public class YmclVideoNormalizer {

	/** 关键帧最大间隔（秒）：转码目标 2 秒，留 0.5 秒余量。 */
	public static final double MAX_KEYFRAME_GAP_SECONDS = 2.5;
	static final List<String> FFMPEG_ARGS = List.of(
			"-an", "-c:v", "libx264", "-profile:v", "main", "-level:v", "4.0", "-pix_fmt", "yuv420p",
			"-preset", "slow", "-crf", "21", "-maxrate", "6M", "-bufsize", "12M",
			"-g", "60", "-keyint_min", "60", "-sc_threshold", "0", "-bf", "0",
			"-x264-params", "open-gop=0", "-movflags", "+faststart");
	private static final Set<String> OK_PROFILES = Set.of("main", "baseline", "constrained baseline");
	private static final long TIMEOUT_SECONDS = 600;
	private static final long TOOL_RECHECK_MILLIS = 10 * 60 * 1000L;

	public record Result(byte[] bytes, String extension, boolean transcoded, String warning) {}

	private final String ffmpeg;
	private final String ffprobe;
	private volatile Boolean toolsAvailable;
	private volatile long toolsCheckedAt;

	public YmclVideoNormalizer() {
		this("ffmpeg", "ffprobe");
	}

	YmclVideoNormalizer(String ffmpeg, String ffprobe) {
		this.ffmpeg = ffmpeg;
		this.ffprobe = ffprobe;
	}

	public Result normalize(byte[] bytes, String extension) {
		String ext = extension.toLowerCase(Locale.ROOT);
		Double gap = "mp4".equals(ext) ? maxKeyframeGapSeconds(bytes) : null;
		if (toolsAvailable()) {
			try {
				if ("mp4".equals(ext) && gap != null && gap <= MAX_KEYFRAME_GAP_SECONDS && compliantStream(bytes)) {
					return new Result(bytes, ext, false, null);
				}
				return new Result(transcode(bytes, ext), "mp4", true, null);
			} catch (IOException | RuntimeException error) {
				return new Result(bytes, ext, false, gapWarning(gap, "自动转码失败（" + reason(error) + "），已按原文件保存。"));
			} catch (InterruptedException error) {
				Thread.currentThread().interrupt();
				return new Result(bytes, ext, false, gapWarning(gap, "自动转码被中断，已按原文件保存。"));
			}
		}
		return new Result(bytes, ext, false, gapWarning(gap, "服务器未安装 ffmpeg，无法自动转码。"));
	}

	private static String gapWarning(Double gap, String prefix) {
		if (gap == null || gap <= MAX_KEYFRAME_GAP_SECONDS) {
			return prefix.contains("失败") || prefix.contains("中断") ? prefix : null;
		}
		return prefix + String.format(Locale.ROOT,
				"该视频关键帧间隔约 %.1f 秒，播放卡顿或循环时可能花屏（绿屏/马赛克）。建议重新编码为每 2 秒一个关键帧后再上传，例如："
						+ "ffmpeg -i in.mp4 %s out.mp4", gap, String.join(" ", FFMPEG_ARGS));
	}

	private static String reason(Exception error) {
		String message = error.getMessage();
		return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
	}

	boolean toolsAvailable() {
		long now = System.currentTimeMillis();
		Boolean cached = toolsAvailable;
		if (cached != null && now - toolsCheckedAt < TOOL_RECHECK_MILLIS) return cached;
		boolean ok = runs(ffmpeg, "-version") && runs(ffprobe, "-version");
		toolsAvailable = ok;
		toolsCheckedAt = now;
		return ok;
	}

	private static boolean runs(String... command) {
		try {
			Process process = new ProcessBuilder(command).redirectErrorStream(true)
					.redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
			if (!process.waitFor(10, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				return false;
			}
			return process.exitValue() == 0;
		} catch (IOException error) {
			return false;
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private boolean compliantStream(byte[] bytes) throws IOException, InterruptedException {
		Path dir = Files.createTempDirectory("ymcl-video-");
		try {
			Path in = dir.resolve("in.mp4");
			Files.write(in, bytes);
			Path out = dir.resolve("probe.json");
			int code = run(List.of(ffprobe, "-v", "error", "-select_streams", "v:0", "-show_entries",
					"stream=codec_name,profile,level,pix_fmt", "-of", "json", in.toString()), out);
			if (code != 0) return false;
			JsonNode streams = new ObjectMapper().readTree(out.toFile()).path("streams");
			if (!streams.isArray() || streams.isEmpty()) return false;
			JsonNode stream = streams.get(0);
			return "h264".equals(stream.path("codec_name").asText())
					&& OK_PROFILES.contains(stream.path("profile").asText().toLowerCase(Locale.ROOT))
					&& stream.path("level").asInt(99) <= 40
					&& "yuv420p".equals(stream.path("pix_fmt").asText());
		} finally {
			deleteQuietly(dir);
		}
	}

	private byte[] transcode(byte[] bytes, String ext) throws IOException, InterruptedException {
		Path dir = Files.createTempDirectory("ymcl-video-");
		try {
			Path in = dir.resolve("in." + ext);
			Path out = dir.resolve("out.mp4");
			Files.write(in, bytes);
			List<String> command = new ArrayList<>(List.of(ffmpeg, "-nostdin", "-y", "-v", "error", "-i", in.toString()));
			command.addAll(FFMPEG_ARGS);
			command.add(out.toString());
			int code = run(command, dir.resolve("ffmpeg.log"));
			if (code != 0 || !Files.exists(out) || Files.size(out) == 0) {
				throw new IOException("ffmpeg 退出码 " + code);
			}
			return Files.readAllBytes(out);
		} finally {
			deleteQuietly(dir);
		}
	}

	private static int run(List<String> command, Path output) throws IOException, InterruptedException {
		Process process = new ProcessBuilder(command).redirectErrorStream(true)
				.redirectOutput(output.toFile()).start();
		if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
			process.destroyForcibly();
			throw new IOException("超过 " + TIMEOUT_SECONDS + " 秒");
		}
		return process.exitValue();
	}

	private static void deleteQuietly(Path dir) {
		try (var paths = Files.walk(dir)) {
			paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
		} catch (IOException ignored) {
			// 临时目录清理失败不影响上传结果
		}
	}

	// ------------------------------------------------------------------
	// MP4 关键帧间隔（纯 Java，无需 ffmpeg）：第一条视频轨的 stts + stss。
	// 返回最大关键帧间隔（秒，含最后一个关键帧到结尾）；无法解析（分片 MP4 等）返回 null。
	// ------------------------------------------------------------------
	public static Double maxKeyframeGapSeconds(byte[] bytes) {
		try {
			ByteBuffer moov = child(ByteBuffer.wrap(bytes), "moov");
			if (moov == null) return null;
			for (ByteBuffer trak : children(moov, "trak")) {
				ByteBuffer mdia = child(trak, "mdia");
				if (mdia == null) continue;
				ByteBuffer hdlr = child(mdia, "hdlr");
				if (hdlr == null || hdlr.remaining() < 12 || !"vide".equals(fourcc(hdlr, hdlr.position() + 8))) continue;
				ByteBuffer mdhd = child(mdia, "mdhd");
				ByteBuffer stbl = path(mdia, "minf", "stbl");
				if (mdhd == null || stbl == null) return null;
				long timescale = mdhd.get(mdhd.position()) == 1
						? Integer.toUnsignedLong(mdhd.getInt(mdhd.position() + 20))
						: Integer.toUnsignedLong(mdhd.getInt(mdhd.position() + 12));
				ByteBuffer stts = child(stbl, "stts");
				if (stts == null || timescale <= 0) return null;
				return gap(stts, child(stbl, "stss"), timescale);
			}
			return null;
		} catch (RuntimeException error) {
			return null;
		}
	}

	private static Double gap(ByteBuffer stts, ByteBuffer stss, long timescale) {
		int base = stts.position();
		long runs = Integer.toUnsignedLong(stts.getInt(base + 4));
		List<long[]> entries = new ArrayList<>();
		long samples = 0;
		long total = 0;
		long maxDelta = 0;
		for (int i = 0; i < runs; i++) {
			long count = Integer.toUnsignedLong(stts.getInt(base + 8 + i * 8));
			long delta = Integer.toUnsignedLong(stts.getInt(base + 12 + i * 8));
			entries.add(new long[] {samples, count, delta, total});
			samples += count;
			total += count * delta;
			if (count > 0) maxDelta = Math.max(maxDelta, delta);
		}
		if (samples == 0) return null;
		if (stss == null) return (double) maxDelta / timescale;
		int sBase = stss.position();
		long keys = Integer.toUnsignedLong(stss.getInt(sBase + 4));
		if (keys == 0) return (double) total / timescale;
		long previous = -1;
		long max = 0;
		int run = 0;
		for (int i = 0; i < keys; i++) {
			long sample = Integer.toUnsignedLong(stss.getInt(sBase + 8 + i * 4)) - 1;
			while (run < entries.size() - 1 && sample >= entries.get(run)[0] + entries.get(run)[1]) run++;
			long[] e = entries.get(run);
			long time = e[3] + (sample - e[0]) * e[2];
			max = Math.max(max, previous < 0 ? time : time - previous);
			previous = time;
		}
		max = Math.max(max, total - previous);
		return (double) max / timescale;
	}

	private static ByteBuffer path(ByteBuffer parent, String... types) {
		ByteBuffer current = parent;
		for (String type : types) {
			current = child(current, type);
			if (current == null) return null;
		}
		return current;
	}

	private static ByteBuffer child(ByteBuffer parent, String type) {
		List<ByteBuffer> found = children(parent, type);
		return found.isEmpty() ? null : found.get(0);
	}

	/** 子 box 的负载（position = 负载起点，limit = 负载终点）。 */
	private static List<ByteBuffer> children(ByteBuffer parent, String type) {
		List<ByteBuffer> found = new ArrayList<>();
		int position = parent.position();
		int end = parent.limit();
		while (position + 8 <= end) {
			long size = Integer.toUnsignedLong(parent.getInt(position));
			String boxType = fourcc(parent, position + 4);
			int header = 8;
			if (size == 1) {
				if (position + 16 > end) break;
				size = parent.getLong(position + 8);
				header = 16;
			} else if (size == 0) {
				size = end - position;
			}
			if (size < header || position + size > end) break;
			if (boxType.equals(type)) {
				ByteBuffer slice = parent.duplicate();
				slice.limit((int) (position + size));
				slice.position(position + header);
				found.add(slice);
			}
			position += (int) size;
		}
		return found;
	}

	private static String fourcc(ByteBuffer buffer, int offset) {
		byte[] chars = new byte[4];
		for (int i = 0; i < 4; i++) chars[i] = buffer.get(offset + i);
		return new String(chars, java.nio.charset.StandardCharsets.ISO_8859_1);
	}
}
