package online.yudream.base.plugin.ymcl.interfaces.controller;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.ymcl.application.service.YmclHomeMediaService;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.interfaces.support.PathSegments;
import online.yudream.base.plugin.ymcl.interfaces.support.YmclObjectDownloads;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** 管理员上传首页媒体；公开读取支持音视频播放所需的单段 Range。 */
public final class YmclHomeMediaController {
	private final YmclHomeMediaService media;
	private final ObjectMapper json = new ObjectMapper(JsonFactory.builder()
			.streamReadConstraints(StreamReadConstraints.builder()
					.maxStringLength((YmclHomeMediaService.MAX_VIDEO_BYTES + 2) / 3 * 4)
					.build())
			.build());

	public YmclHomeMediaController(YmclHomeMediaService media) {
		this.media = media;
	}

	private record UploadBody(String kind, String name, String data) {}

	@PluginHttpEndpoint(method = "POST", path = "/v1/admin/home/media", permission = YmclAdapterPlugin.DESIGN_PERMISSION)
	public PluginHttpResponse upload(PluginHttpRequest request) {
		if (!request.parts().isEmpty()) {
			var kind = request.parts().get("kind");
			var file = request.parts().get("file");
			if (kind == null || kind.isFile() || kind.data().length > 5 || file == null || !file.isFile()) {
				return YmclSessionController.errorResponse(400, "invalid_body", "请选择要上传的媒体文件");
			}
			try {
				return PluginHttpResponse.json(200, media.uploadFile(kind.text(), file.filename(), file.data()));
			} catch (IllegalArgumentException error) {
				return YmclSessionController.errorResponse(400, "invalid_media", error.getMessage());
			}
		}
		UploadBody body;
		try {
			body = json.readValue(request.body(), UploadBody.class);
		} catch (Exception error) {
			return YmclSessionController.errorResponse(400, "invalid_body", "请选择要上传的媒体文件");
		}
		if (body == null) return YmclSessionController.errorResponse(400, "invalid_body", "上传文件不能为空");
		try {
			return PluginHttpResponse.json(200, media.upload(body.kind(), body.name(), body.data()));
		} catch (IllegalArgumentException error) {
			return YmclSessionController.errorResponse(400, "invalid_media", error.getMessage());
		}
	}

	@PluginHttpEndpoint(method = "GET", path = "/v1/home/media/{key}", wrapResult = false)
	public PluginHttpResponse get(PluginHttpRequest request) {
		return respond(request, false);
	}

	@PluginHttpEndpoint(method = "HEAD", path = "/v1/home/media/{key}", wrapResult = false)
	public PluginHttpResponse head(PluginHttpRequest request) {
		return respond(request, true);
	}

	private PluginHttpResponse respond(PluginHttpRequest request, boolean head) {
		String key = PathSegments.segment(request.path(), 3);
		var stored = media.find(key);
		if (stored == null) return PluginHttpResponse.rawJson(404, Map.of("error", "media_not_found"));
		try (var input = stored.inputStream()) {
			byte[] all = stored.contentLength() == null ? input.readAllBytes() : null;
			long length = all == null ? stored.contentLength() : all.length;
			Map<String, String> headers = new LinkedHashMap<>();
			headers.put("Content-Length", String.valueOf(length));
			headers.put("Accept-Ranges", "bytes");
			headers.put("ETag", "\"" + key + "\"");
			headers.put("Cache-Control", "public, max-age=31536000, immutable");
			headers.put("X-Content-Type-Options", "nosniff");
			if (head) return new PluginHttpResponse(200, headers, stored.contentType(), new byte[0], false);
			String range = header(request, "Range");
			String ifRange = header(request, "If-Range");
			if (range == null || ifRange != null && !ifRange.equals(headers.get("ETag"))) {
				return new PluginHttpResponse(200, headers, stored.contentType(), all == null ? input.readAllBytes() : all, false);
			}
			long[] bounds = YmclObjectDownloads.range(range, length);
			if (bounds == null) {
				headers.put("Content-Range", "bytes */" + length);
				headers.put("Content-Length", "0");
				return new PluginHttpResponse(416, headers, stored.contentType(), new byte[0], false);
			}
			int count = Math.toIntExact(bounds[1] - bounds[0] + 1);
			byte[] part;
			if (all == null) {
				input.skipNBytes(bounds[0]);
				part = input.readNBytes(count);
				if (part.length != count) throw new IOException("Incomplete media range");
			} else {
				part = java.util.Arrays.copyOfRange(all, (int) bounds[0], (int) bounds[1] + 1);
			}
			headers.put("Content-Range", "bytes " + bounds[0] + "-" + bounds[1] + "/" + length);
			headers.put("Content-Length", String.valueOf(part.length));
			return new PluginHttpResponse(206, headers, stored.contentType(), part, false);
		} catch (IOException error) {
			return PluginHttpResponse.rawJson(500, Map.of("error", "media_read_failed"));
		}
	}

	private static String header(PluginHttpRequest request, String name) {
		if (request.headers() == null) return null;
		return request.headers().entrySet().stream().filter(entry -> name.equalsIgnoreCase(entry.getKey()))
				.flatMap(entry -> entry.getValue().stream()).findFirst().orElse(null);
	}
}
