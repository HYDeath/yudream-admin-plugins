package online.yudream.base.plugin.ymcl.interfaces.support;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.ymcl.application.service.YmclPdsMirrorService;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** 公共对象分发：GET 用 PDS 签名链接，HEAD 自返元数据，本地回退支持单段 Range。 */
public final class YmclObjectDownloads {
    private final PluginFileStore files;
    private final Supplier<YmclPdsMirrorService> mirrors;

    public YmclObjectDownloads(PluginFileStore files, YmclPdsMirrorService mirrors) {
        this(files, () -> mirrors);
    }

    public YmclObjectDownloads(PluginFileStore files, Supplier<YmclPdsMirrorService> mirrors) {
        this.files = files;
        this.mirrors = mirrors;
    }

    public PluginHttpResponse respond(PluginHttpRequest request, String sha512, boolean head) {
        return respond(request, sha512, head, false);
    }

    public PluginHttpResponse respond(PluginHttpRequest request, String sha512, boolean head, boolean privateObject) {
        var mirrors = this.mirrors.get();
        String hash = YmclPdsMirrorService.hash(sha512);
        if (hash == null) return error(400, "invalid_sha512");
        if (!privateObject && head) {
            var ready = mirrors.ready(hash);
            if (ready.isPresent() && ready.get().get("size") instanceof Number size) {
                return bytes(200, metadata(hash, size.longValue(), privateObject), new byte[0]);
            }
        } else if (!privateObject) {
            var url = mirrors.downloadUrl(hash);
            if (url.isPresent()) {
                mirrors.recordDownload(true);
                return redirect(url.get());
            }
        }
        online.yudream.base.plugin.spi.system.storage.PluginStoredFile stored;
        try { stored = files.get("cas/" + hash); }
        catch (RuntimeException e) { stored = null; }
        if (stored == null) {
            var original = mirrors.originalUrl(hash);
            if (!privateObject && !head && original.isPresent()) {
                mirrors.recordDownload(false);
                return redirect(original.get());
            }
            return error(404, "object_not_found");
        }
        try (var input = stored.inputStream()) {
            Long length = stored.contentLength();
            if (head && length != null) return bytes(200, metadata(hash, length, privateObject), new byte[0]);
            if (length == null) {
                byte[] content = input.readAllBytes();
                if (!head) mirrors.recordDownload(false);
                return bytes(200, metadata(hash, content.length, privateObject), head ? new byte[0] : content);
            }
            Map<String, String> headers = metadata(hash, length, privateObject);
            String range = header(request, "Range");
            if (range != null && header(request, "If-Range") != null
                    && !headers.get("ETag").equals(header(request, "If-Range"))) range = null;
            if (range == null) {
                var content = input.readAllBytes();
                mirrors.recordDownload(false);
                return bytes(200, headers, content);
            }
            long[] limits = range(range, length);
            if (limits == null) {
                headers.put("Content-Range", "bytes */" + length);
                headers.put("Content-Length", "0");
                return bytes(416, headers, new byte[0]);
            }
            long count = limits[1] - limits[0] + 1;
            if (count > Integer.MAX_VALUE) return error(413, "range_too_large");
            input.skipNBytes(limits[0]);
            byte[] content = input.readNBytes((int) count);
            if (content.length != count) throw new IOException("short read");
            headers.put("Content-Length", String.valueOf(count));
            headers.put("Content-Range", "bytes " + limits[0] + "-" + limits[1] + "/" + length);
            mirrors.recordDownload(false);
            return bytes(206, headers, content);
        } catch (IOException e) { return error(500, "object_read_failed"); }
    }

    public static long[] range(String range, long size) {
        if (!range.matches("bytes=[0-9]*-[0-9]*") || size <= 0) return null;
        String[] values = range.substring(6).split("-", -1);
        try {
            long start, end;
            if (values[0].isEmpty()) {
                long suffix = Long.parseLong(values[1]);
                if (suffix <= 0) return null;
                start = Math.max(0, size - suffix);
                end = size - 1;
            } else {
                start = Long.parseLong(values[0]);
                end = values[1].isEmpty() ? size - 1 : Math.min(size - 1, Long.parseLong(values[1]));
            }
            return start >= size || start > end ? null : new long[]{start, end};
        } catch (NumberFormatException e) { return null; }
    }

    private static Map<String, String> metadata(String hash, long size, boolean privateObject) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Length", String.valueOf(size));
        headers.put("Accept-Ranges", "bytes");
        headers.put("ETag", "\"" + hash + "\"");
        headers.put("Cache-Control", privateObject ? "private, no-store" : "public, max-age=31536000, immutable");
        if (privateObject) headers.put("Vary", "Authorization, Cookie");
        return headers;
    }
    private static PluginHttpResponse redirect(String url) {
        return bytes(302, Map.of("Location", url, "Cache-Control", "no-store", "Referrer-Policy", "no-referrer"), new byte[0]);
    }
    private static PluginHttpResponse bytes(int status, Map<String, String> headers, byte[] content) {
        return new PluginHttpResponse(status, headers, "application/octet-stream", content, false);
    }
    private static PluginHttpResponse error(int status, String code) {
        return PluginHttpResponse.rawJson(status, Map.of("error", code, "message", code));
    }
    private static String header(PluginHttpRequest request, String name) {
        if (request.headers() == null) return null;
        return request.headers().entrySet().stream().filter(item -> name.equalsIgnoreCase(item.getKey()))
                .flatMap(item -> item.getValue().stream()).findFirst().orElse(null);
    }
}
