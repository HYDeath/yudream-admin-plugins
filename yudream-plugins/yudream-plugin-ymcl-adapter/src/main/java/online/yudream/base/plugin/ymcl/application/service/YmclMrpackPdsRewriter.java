package online.yudream.base.plugin.ymcl.application.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** 只重写 index.files.downloads，原有 env/hashes/dependencies/mip.json/overrides 均保留。 */
public final class YmclMrpackPdsRewriter {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Supplier<YmclPdsMirrorService> mirrors;

    public YmclMrpackPdsRewriter(YmclPdsMirrorService mirrors) { this(() -> mirrors); }
    public YmclMrpackPdsRewriter(Supplier<YmclPdsMirrorService> mirrors) { this.mirrors = mirrors; }

    public byte[] rewrite(byte[] archive, String origin) throws IOException {
        var mirrors = this.mirrors.get();
        if (!mirrors.enabled()) return archive;
        var temp = Files.createTempFile("ymcl-pds-mrpack-", ".zip");
        try {
            Files.write(temp, archive);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipFile input = new ZipFile(temp.toFile(), StandardCharsets.UTF_8);
                 ZipOutputStream output = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
                var entries = input.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    ZipEntry copy = new ZipEntry(entry.getName());
                    if (entry.getTime() >= 0) copy.setTime(entry.getTime());
                    output.putNextEntry(copy);
                    try (var stream = input.getInputStream(entry)) {
                        if ("modrinth.index.json".equals(entry.getName())) {
                            Map<String, Object> index = JSON.readValue(stream, new TypeReference<>() {});
                            for (Map<String, Object> file : YmclPdsMirrorService.maps(index.get("files"))) {
                                if (!(file.get("hashes") instanceof Map<?, ?> hashes)) continue;
                                String hash = YmclPdsMirrorService.hash(String.valueOf(hashes.get("sha512")));
                                if (hash == null || !(file.get("downloads") instanceof List<?> downloads)) continue;
                                List<String> sources = new ArrayList<>();
                                sources.add(mirrors.gatewayUrl(origin, hash));
                                for (Object value : downloads) {
                                    if (value instanceof String url && !sources.contains(url)) sources.add(url);
                                }
                                file.put("downloads", sources);
                            }
                            output.write(JSON.writeValueAsBytes(index));
                        } else stream.transferTo(output);
                    }
                    output.closeEntry();
                }
            }
            return bytes.toByteArray();
        } finally { Files.deleteIfExists(temp); }
    }
}
