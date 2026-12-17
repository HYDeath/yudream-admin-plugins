package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/** 域首页媒体：设计权限上传，内容寻址保存，成员通过稳定公开地址读取。 */
public final class YmclHomeMediaService {

	public static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
	public static final int MAX_AUDIO_BYTES = 30 * 1024 * 1024;
	public static final int MAX_VIDEO_BYTES = 200 * 1024 * 1024;
	private static final Map<String, String> TYPES = Map.of(
			"png", "image/png", "jpg", "image/jpeg", "gif", "image/gif", "webp", "image/webp",
			"mp3", "audio/mpeg", "ogg", "audio/ogg", "wav", "audio/wav",
			"mp4", "video/mp4", "webm", "video/webm");
	private final PluginFileStore files;
	private final YmclVideoNormalizer videos;

	public YmclHomeMediaService(PluginFileStore files) {
		this(files, new YmclVideoNormalizer());
	}

	public YmclHomeMediaService(PluginFileStore files, YmclVideoNormalizer videos) {
		this.files = files;
		this.videos = videos;
	}

	/**
	 * 上传结果。视频上传会先规整：{@code transcoded} 表示已按固定参数转码（2 秒一个关键帧的 H.264 Main MP4），
	 * {@code warning} 为需要提示管理员的中文说明（如关键帧过稀但服务器无 ffmpeg），没有则为 null。
	 */
	public record Upload(String url, String name, long size, String contentType, boolean transcoded, String warning) {}
	private record Format(String extension, String contentType, int limit) {}

	/** 保留已发布的 JSON 上传契约，供尚未刷新的管理页面使用。 */
	public Upload upload(String kind, String name, String data) {
		Format format = format(kind, name);
		if (data == null || data.isBlank()) throw new IllegalArgumentException("上传文件不能为空");
		if (data.length() > ((long) format.limit() + 2) / 3 * 4) {
			throw new IllegalArgumentException("文件超过上传大小限制");
		}
		byte[] bytes;
		try {
			bytes = Base64.getDecoder().decode(data);
		} catch (IllegalArgumentException error) {
			throw new IllegalArgumentException("文件内容无法解码");
		}
		return store(name, format, bytes);
	}

	public Upload uploadFile(String kind, String name, byte[] bytes) {
		return store(name, format(kind, name), bytes);
	}

	private static Format format(String kind, String name) {
		if (!"image".equals(kind) && !"audio".equals(kind) && !"video".equals(kind)) {
			throw new IllegalArgumentException("请选择背景图片、视频或背景音乐");
		}
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("上传文件不能为空");
		}
		String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
		if ("jpeg".equals(extension)) extension = "jpg";
		String type = TYPES.get(extension);
		if (type == null || !type.startsWith(kind + "/")) {
			throw new IllegalArgumentException(switch (kind) {
				case "image" -> "请选择 PNG、JPG、GIF 或 WebP 图片";
				case "video" -> "请选择 MP4 或 WebM 视频";
				default -> "请选择 MP3、OGG 或 WAV 音频";
			});
		}
		int limit = switch (kind) {
			case "image" -> MAX_IMAGE_BYTES;
			case "video" -> MAX_VIDEO_BYTES;
			default -> MAX_AUDIO_BYTES;
		};
		return new Format(extension, type, limit);
	}

	private Upload store(String name, Format format, byte[] bytes) {
		if (bytes == null || bytes.length == 0 || bytes.length > format.limit()) {
			throw new IllegalArgumentException("文件为空或超过上传大小限制");
		}
		boolean matches = switch (format.extension()) {
			case "png" -> bytes.length >= 8 && bytes[0] == (byte) 0x89 && starts(bytes, 1, "PNG\r\n\u001a\n");
			case "jpg" -> bytes.length >= 3 && bytes[0] == (byte) 0xff
					&& bytes[1] == (byte) 0xd8 && bytes[2] == (byte) 0xff;
			case "gif" -> starts(bytes, 0, "GIF87a") || starts(bytes, 0, "GIF89a");
			case "webp" -> starts(bytes, 0, "RIFF") && starts(bytes, 8, "WEBP");
			case "mp3" -> starts(bytes, 0, "ID3") || bytes.length >= 2
					&& bytes[0] == (byte) 0xff && (bytes[1] & 0xe0) == 0xe0;
			case "ogg" -> starts(bytes, 0, "OggS");
			case "wav" -> starts(bytes, 0, "RIFF") && starts(bytes, 8, "WAVE");
			case "mp4" -> bytes.length >= 16 && starts(bytes, 4, "ftyp");
			case "webm" -> bytes.length >= 4 && bytes[0] == 0x1a && bytes[1] == 0x45
					&& bytes[2] == (byte) 0xdf && bytes[3] == (byte) 0xa3;
			default -> false;
		};
		if (!matches) throw new IllegalArgumentException("文件内容与所选媒体格式不符");
		boolean transcoded = false;
		String warning = null;
		if (format.contentType().startsWith("video/")) {
			YmclVideoNormalizer.Result result = videos.normalize(bytes, format.extension());
			bytes = result.bytes();
			transcoded = result.transcoded();
			warning = result.warning();
			if (!result.extension().equals(format.extension())) {
				format = new Format(result.extension(), TYPES.get(result.extension()), format.limit());
			}
		}
		String key;
		try {
			key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) + "." + format.extension();
		} catch (NoSuchAlgorithmException error) {
			throw new IllegalStateException(error);
		}
		files.put("home-media/" + key, new ByteArrayInputStream(bytes), bytes.length, format.contentType());
		return new Upload("/api/plugins/ymcl-adapter/v1/home/media/" + key, name, bytes.length, format.contentType(),
				transcoded, warning);
	}

	public PluginStoredFile find(String key) {
		if (key == null || !key.matches("[a-f0-9]{64}\\.(png|jpg|gif|webp|mp3|ogg|wav|mp4|webm)")) return null;
		try {
			return files.get("home-media/" + key);
		} catch (RuntimeException error) {
			return null;
		}
	}

	private static boolean starts(byte[] bytes, int offset, String signature) {
		byte[] expected = signature.getBytes(StandardCharsets.US_ASCII);
		if (bytes.length < offset + expected.length) return false;
		for (int index = 0; index < expected.length; index++) {
			if (bytes[offset + index] != expected[index]) return false;
		}
		return true;
	}
}
