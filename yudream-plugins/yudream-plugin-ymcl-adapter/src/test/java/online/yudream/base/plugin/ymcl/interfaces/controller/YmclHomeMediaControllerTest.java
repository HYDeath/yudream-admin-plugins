package online.yudream.base.plugin.ymcl.interfaces.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;
import online.yudream.base.plugin.ymcl.application.service.YmclHomeMediaService;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class YmclHomeMediaControllerTest {

	private final MediaFiles files = new MediaFiles();
	private final YmclHomeMediaService media = new YmclHomeMediaService(files);
	private final YmclHomeMediaController controller = new YmclHomeMediaController(media);
	private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 1, 2, 3};
	private static final byte[] AUDIO = "ID3test-music-content".getBytes(StandardCharsets.US_ASCII);

	@Test
	void onlyDesignersCanUploadAndMembersCanReadWithoutAdminPermission() throws Exception {
		var upload = YmclHomeMediaController.class.getMethod("upload", PluginHttpRequest.class)
				.getAnnotation(PluginHttpEndpoint.class);
		assertEquals("POST", upload.method());
		assertEquals("/v1/admin/home/media", upload.path());
		assertEquals(YmclAdapterPlugin.DESIGN_PERMISSION, upload.permission());
		for (String method : List.of("get", "head")) {
			var endpoint = YmclHomeMediaController.class.getMethod(method, PluginHttpRequest.class)
					.getAnnotation(PluginHttpEndpoint.class);
			assertEquals("", endpoint.permission());
			assertFalse(endpoint.wrapResult());
		}
	}

	@Test
	void uploadedImagesUseStableContentAddressesAndRetainMimeType() throws Exception {
		String body = new ObjectMapper().writeValueAsString(Map.of(
				"kind", "image", "name", "背景.PNG", "data", encode(PNG)));
		var response = controller.upload(request("POST", "/v1/admin/home/media", Map.of(), body));
		assertEquals(200, response.status());
		var uploaded = (YmclHomeMediaService.Upload) response.body();
		assertEquals("背景.PNG", uploaded.name());
		assertEquals("image/png", uploaded.contentType());
		assertEquals(PNG.length, uploaded.size());
		assertTrue(uploaded.url().matches("/api/plugins/ymcl-adapter/v1/home/media/[a-f0-9]{64}\\.png"));
		assertEquals(uploaded.url(), media.upload("image", "另一张.png", encode(PNG)).url());
		assertEquals(1, files.bytes.size());

		var downloaded = controller.get(mediaRequest("GET", uploaded.url(), Map.of()));
		assertEquals(200, downloaded.status());
		assertFalse(downloaded.wrapped());
		assertEquals("image/png", downloaded.contentType());
		assertArrayEquals(PNG, (byte[]) downloaded.body());
		assertEquals("nosniff", downloaded.headers().get("X-Content-Type-Options"));
		assertTrue(downloaded.headers().get("Cache-Control").contains("immutable"));
	}

	@Test
	void invalidMediaNeverWritesToStorage() {
		assertThrows(IllegalArgumentException.class, () -> media.upload("video", "movie.mp3", encode(AUDIO)));
		assertThrows(IllegalArgumentException.class, () -> media.upload("image", "image.svg", encode(PNG)));
		assertThrows(IllegalArgumentException.class, () -> media.upload("audio", "image.png", encode(PNG)));
		assertThrows(IllegalArgumentException.class, () -> media.upload("video", "movie.mp4", encode(PNG)));
		assertThrows(IllegalArgumentException.class, () -> media.upload("video", "movie.webm", encode(AUDIO)));
		assertThrows(IllegalArgumentException.class, () -> media.upload("image", "image.png", "not base64!"));
		assertThrows(IllegalArgumentException.class, () -> media.upload("image", "image.png", encode(AUDIO)));
		assertThrows(IllegalArgumentException.class, () -> media.upload("image", "image.png", ""));
		assertThrows(IllegalArgumentException.class, () -> media.upload("image", null, encode(PNG)));
		String tooLarge = "A".repeat((YmclHomeMediaService.MAX_IMAGE_BYTES + 2) / 3 * 4 + 4);
		assertThrows(IllegalArgumentException.class, () -> media.upload("image", "image.png", tooLarge));
		assertTrue(files.bytes.isEmpty());
		assertEquals(400, controller.upload(request("POST", "/v1/admin/home/media", Map.of(), "null")).status());
		assertEquals(400, controller.upload(request("POST", "/v1/admin/home/media", Map.of(), "{")).status());
		assertEquals(400, controller.upload(request("POST", "/v1/admin/home/media", Map.of(), "{}")).status());
	}

	@Test
	void videosSupportUploadAndPartialPlaybackWithTheCorrectMimeType() throws Exception {
		Map<String, byte[]> videos = Map.of(
				"mp4", new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 0, 0, 'm', 'p', '4', '2'},
				"webm", new byte[]{0x1a, 0x45, (byte) 0xdf, (byte) 0xa3, (byte) 0x87, 0x42, (byte) 0x82, (byte) 0x84, 'w', 'e', 'b', 'm'});
		for (var entry : videos.entrySet()) {
			var response = controller.upload(multipart("video", "背景." + entry.getKey(), entry.getValue()));
			assertEquals(200, response.status());
			var uploaded = (YmclHomeMediaService.Upload) response.body();
			assertEquals("video/" + entry.getKey(), uploaded.contentType());
			assertEquals(entry.getValue().length, uploaded.size());
			assertEquals(uploaded.url(), media.upload("video", "重复." + entry.getKey(), encode(entry.getValue())).url());
			var head = controller.head(mediaRequest("HEAD", uploaded.url(), Map.of()));
			assertEquals(200, head.status());
			assertEquals(uploaded.contentType(), head.contentType());
			var part = controller.get(mediaRequest("GET", uploaded.url(), Map.of("Range", List.of("bytes=4-7"))));
			assertEquals(206, part.status());
			assertEquals(uploaded.contentType(), part.contentType());
			assertEquals("bytes 4-7/" + entry.getValue().length, part.headers().get("Content-Range"));
			assertArrayEquals(Arrays.copyOfRange(entry.getValue(), 4, 8), (byte[]) part.body());
		}
		assertEquals(0, files.fullReads);
	}

	@Test
	void fullTwoHundredMbVideosCanBeUploadedAsMultipartAndReadBack() {
		byte[] video = new byte[200 * 1024 * 1024];
		System.arraycopy(new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'}, 0, video, 0, 12);
		video[video.length - 1] = 42;
		var response = controller.upload(multipart("video", "背景.mp4", video));
		assertEquals(200, response.status());
		var uploaded = (YmclHomeMediaService.Upload) response.body();
		assertEquals("背景.mp4", uploaded.name());
		assertEquals(video.length, uploaded.size());
		assertEquals("video/mp4", uploaded.contentType());
		assertEquals(1, files.bytes.size());
		assertArrayEquals(video, files.bytes.values().iterator().next());
		var tail = controller.get(mediaRequest("GET", uploaded.url(), Map.of("Range", List.of("bytes=-1"))));
		assertEquals(206, tail.status());
		assertArrayEquals(new byte[]{42}, (byte[]) tail.body());
		assertEquals(0, files.fullReads);
	}

	@Test
	void multipartValidatesFilesAndRetainsTheLimitsForEachMediaKind() {
		for (String kind : List.of("image", "audio", "video")) {
			int limit = switch (kind) {
				case "image" -> 10 * 1024 * 1024;
				case "audio" -> 30 * 1024 * 1024;
				default -> 200 * 1024 * 1024;
			};
			String name = switch (kind) {
				case "image" -> "image.png";
				case "audio" -> "music.mp3";
				default -> "movie.mp4";
			};
			assertEquals(400, controller.upload(multipart(kind, name, new byte[limit + 1])).status());
		}
		assertEquals(400, controller.upload(multipart("video", "movie.mp4", PNG)).status());
		assertEquals(400, controller.upload(multipart("image", "image.svg", PNG)).status());
		assertEquals(400, controller.upload(multipart("audio", "music.mp3", new byte[0])).status());
		assertEquals(400, controller.upload(multipart("unknown", "image.png", PNG)).status());
		for (Map<String, PluginHttpPart> parts : List.of(
				Map.of("file", new PluginHttpPart("file", "image.png", "image/png", PNG)),
				Map.of("kind", new PluginHttpPart("kind", null, "text/plain", "image".getBytes(StandardCharsets.UTF_8))),
				Map.of("kind", new PluginHttpPart("kind", "fake.txt", "text/plain", PNG),
						"file", new PluginHttpPart("file", "image.png", "image/png", PNG)))) {
			assertEquals(400, controller.upload(multipart(parts)).status());
		}
		assertTrue(files.bytes.isEmpty());
	}

	@Test
	void multipartImagesAndAudioRetainTheJsonUploadContentAddresses() {
		for (String kind : List.of("image", "audio")) {
			byte[] bytes = kind.equals("image") ? PNG : AUDIO;
			String name = kind.equals("image") ? "背景.png" : "音乐.mp3";
			var response = controller.upload(multipart(kind, name, bytes));
			assertEquals(200, response.status());
			var uploaded = (YmclHomeMediaService.Upload) response.body();
			assertEquals(name, uploaded.name());
			assertEquals(media.upload(kind, name, encode(bytes)), uploaded);
		}
		assertEquals(2, files.bytes.size());
	}

	@Test
	void headReturnsLengthAndEtagWithoutReadingAudio() {
		var uploaded = media.upload("audio", "主题曲.mp3", encode(AUDIO));
		var head = controller.head(mediaRequest("HEAD", uploaded.url(), Map.of("Range", List.of("bytes=1-3"))));
		assertEquals(200, head.status());
		assertEquals("audio/mpeg", head.contentType());
		assertEquals(String.valueOf(AUDIO.length), head.headers().get("Content-Length"));
		assertEquals("bytes", head.headers().get("Accept-Ranges"));
		assertArrayEquals(new byte[0], (byte[]) head.body());
		assertEquals(0, files.fullReads);
	}

	@Test
	void audioSupportsRangeSuffixAndIfRangeForPlayback() {
		var uploaded = media.upload("audio", "theme.mp3", encode(AUDIO));
		var part = controller.get(mediaRequest("GET", uploaded.url(), Map.of("range", List.of("bytes=3-6"))));
		assertEquals(206, part.status());
		assertEquals("bytes 3-6/" + AUDIO.length, part.headers().get("Content-Range"));
		assertEquals("4", part.headers().get("Content-Length"));
		assertArrayEquals(Arrays.copyOfRange(AUDIO, 3, 7), (byte[]) part.body());
		assertEquals(0, files.fullReads);

		var suffix = controller.get(mediaRequest("GET", uploaded.url(), Map.of("Range", List.of("bytes=-3"))));
		assertEquals(206, suffix.status());
		assertArrayEquals(Arrays.copyOfRange(AUDIO, AUDIO.length - 3, AUDIO.length), (byte[]) suffix.body());
		var matched = controller.get(mediaRequest("GET", uploaded.url(), Map.of(
				"Range", List.of("bytes=4-"), "If-Range", List.of(part.headers().get("ETag")))));
		assertEquals(206, matched.status());
		assertArrayEquals(Arrays.copyOfRange(AUDIO, 4, AUDIO.length), (byte[]) matched.body());
		var changed = controller.get(mediaRequest("GET", uploaded.url(), Map.of(
				"Range", List.of("bytes=4-"), "If-Range", List.of("\"old\""))));
		assertEquals(200, changed.status());
		assertArrayEquals(AUDIO, (byte[]) changed.body());
	}

	@Test
	void invalidRangesAndMissingFilesReturnDefinedErrors() {
		var uploaded = media.upload("audio", "theme.mp3", encode(AUDIO));
		for (String range : List.of("bytes=999-", "bytes=6-2", "bytes=-0", "bytes=0-1,3-4", "invalid")) {
			var response = controller.get(mediaRequest("GET", uploaded.url(), Map.of("Range", List.of(range))));
			assertEquals(416, response.status());
			assertEquals("bytes */" + AUDIO.length, response.headers().get("Content-Range"));
			assertArrayEquals(new byte[0], (byte[]) response.body());
		}
		for (String key : List.of("../secret", "not-a-hash.mp3", "a".repeat(64) + ".mp3", "%2e%2e%2fsecret")) {
			assertEquals(404, controller.get(request("GET", "/v1/home/media/" + key, Map.of(), null)).status());
		}
	}

	@Test
	void allSupportedFormatsHaveTheExpectedPlaybackContentType() throws Exception {
		Map<String, byte[]> formats = Map.of(
				"jpeg", new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff},
				"gif", "GIF89atest".getBytes(StandardCharsets.US_ASCII),
				"webp", "RIFF0000WEBPtest".getBytes(StandardCharsets.US_ASCII),
				"ogg", "OggStest".getBytes(StandardCharsets.US_ASCII),
				"wav", "RIFF0000WAVEtest".getBytes(StandardCharsets.US_ASCII));
		for (var entry : formats.entrySet()) {
			boolean audio = List.of("ogg", "wav").contains(entry.getKey());
			var uploaded = media.upload(audio ? "audio" : "image", "file." + entry.getKey(), encode(entry.getValue()));
			try (var input = media.find(uploaded.url().substring(uploaded.url().lastIndexOf('/') + 1)).inputStream()) {
				assertArrayEquals(entry.getValue(), input.readAllBytes());
			}
			assertEquals((audio ? "audio/" : "image/") + entry.getKey(), uploaded.contentType());
		}
	}

	private static String encode(byte[] data) {
		return Base64.getEncoder().encodeToString(data);
	}

	private static PluginHttpRequest mediaRequest(String method, String url, Map<String, List<String>> headers) {
		return request(method, url.substring("/api/plugins/ymcl-adapter".length()), headers, null);
	}

	private static PluginHttpRequest request(String method, String path, Map<String, List<String>> headers, String body) {
		return new PluginHttpRequest(method, path, headers, Map.of(), body, Map.of(), null);
	}

	private static PluginHttpRequest multipart(String kind, String name, byte[] bytes) {
		return multipart(Map.of(
				"kind", new PluginHttpPart("kind", null, "text/plain", kind.getBytes(StandardCharsets.UTF_8)),
				"file", new PluginHttpPart("file", name, "application/octet-stream", bytes)));
	}

	private static PluginHttpRequest multipart(Map<String, PluginHttpPart> parts) {
		return new PluginHttpRequest("POST", "/v1/admin/home/media",
				Map.of("Content-Type", List.of("multipart/form-data; boundary=test")), Map.of(), null, parts, null);
	}

	private static final class MediaFiles implements PluginFileStore {
		private final Map<String, byte[]> bytes = new LinkedHashMap<>();
		private final Map<String, String> types = new LinkedHashMap<>();
		private int fullReads;

		public String put(String key, InputStream input, long length, String type) {
			try {
				bytes.put(key, input.readAllBytes());
				types.put(key, type);
				return key;
			} catch (IOException error) {
				throw new IllegalStateException(error);
			}
		}

		public PluginStoredFile get(String key) {
			byte[] content = bytes.get(key);
			if (content == null) throw new IllegalStateException("missing");
			return new PluginStoredFile(key, types.get(key), (long) content.length, new ByteArrayInputStream(content) {
				@Override
				public byte[] readAllBytes() {
					fullReads++;
					return super.readAllBytes();
				}
			});
		}

		public void delete(String key) {
			bytes.remove(key);
			types.remove(key);
		}
	}
}
