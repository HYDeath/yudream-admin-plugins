package online.yudream.base.plugin.ymcl.domain.resource;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/** 仅接受两种官方资源路径，query（尤其下载令牌）不属于资源身份。 */
public record YmclResourceRequest(String provider, String projectId, String versionId, String filename, String path) {
    public static YmclResourceRequest modrinth(String project, String version, String file) {
        if (project == null || !project.matches("[A-Za-z0-9]{1,64}")
                || version == null || !version.matches("[A-Za-z0-9][A-Za-z0-9._+~-]{0,127}")) throw new IllegalArgumentException("invalid_resource");
        filename(file);
        return new YmclResourceRequest("modrinth", project, version, file,
                "/data/" + project + "/versions/" + version + "/" + file);
    }

    public static YmclResourceRequest curseforge(String prefix, String suffix, String file) {
        if (prefix == null || !prefix.matches("[1-9][0-9]{0,11}") || suffix == null
                || !suffix.matches("[0-9]{1,3}")) throw new IllegalArgumentException("invalid_resource");
        filename(file);
        long id = Math.addExact(Math.multiplyExact(Long.parseLong(prefix), 1000), Long.parseLong(suffix));
        // 同一 fileId 的 7/007 路径归一；ForgeCDN 实际目录不补零。
        return new YmclResourceRequest("curseforge", "", String.valueOf(id), file,
                "/files/" + prefix + "/" + Long.parseLong(suffix) + "/" + file);
    }

    public static YmclResourceRequest fromPluginPath(String path) {
        if (path == null || path.length() > 2048 || !path.startsWith("/v1/proxy/")) throw new IllegalArgumentException("invalid_resource");
        String[] parts = path.substring("/v1/proxy/".length()).split("/", -1);
        for (int i = 0; i < parts.length; i++) {
            // URL path 中 '+' 是字面字符，不能按表单空格解码。
            parts[i] = URLDecoder.decode(parts[i].replace("+", "%2B"), StandardCharsets.UTF_8);
        }
        if (parts.length == 5 && parts[0].equals("data") && parts[2].equals("versions")) {
            return modrinth(parts[1], parts[3], parts[4]);
        }
        if (parts.length == 4 && parts[0].equals("files")) return curseforge(parts[1], parts[2], parts[3]);
        throw new IllegalArgumentException("invalid_resource");
    }

    private static void filename(String value) {
        if (value == null || value.isBlank() || value.length() > 512 || value.equals(".") || value.equals("..")
                || value.chars().anyMatch(c -> c < 32 || c == 127 || c == '/' || c == '\\' || c == '%' || c == '?' || c == '#')) {
            throw new IllegalArgumentException("invalid_resource_filename");
        }
    }

    public String sourceUrl() {
        try {
            return new URI("https", provider.equals("modrinth") ? "cdn.modrinth.com" : "mediafilez.forgecdn.net",
                    path, null).toASCIIString();
        } catch (URISyntaxException e) { throw new IllegalArgumentException("invalid_resource"); }
    }

    public String id() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((provider + "\n" + path).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
