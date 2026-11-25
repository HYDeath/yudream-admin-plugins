package online.yudream.base.plugin.ymcl.interfaces.controller;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

/** Publish immutable objects to the configured distribution host before exposing their URL. */
final class FtpDistribution {
    private FtpDistribution() {}

    static String publishIfConfigured(byte[] content, String sha512) {
        String root = System.getenv("YMCL_FTP_ROOT");
        if (root == null || root.isBlank()) return null;
        try {
            URI ftp = URI.create(root);
            URI http = URI.create(System.getenv("YMCL_DOWNLOAD_ROOT"));
            if (!"ftp".equals(ftp.getScheme()) || ftp.getHost() == null || ftp.getUserInfo() != null
                    || !java.util.Set.of("https", "http").contains(http.getScheme()) || http.getHost() == null
                    || http.getUserInfo() != null || http.getQuery() != null || http.getFragment() != null
                    || ftp.getQuery() != null || ftp.getFragment() != null) throw new IllegalArgumentException();
            String key = sha512 + "-" + UUID.randomUUID();
            String user = java.util.Objects.requireNonNull(System.getenv("YMCL_FTP_USER"));
            String pass = java.util.Objects.requireNonNull(System.getenv("YMCL_FTP_PASSWORD"));
            URI upload = new URI("ftp", user + ":" + pass, ftp.getHost(), ftp.getPort(),
                    ftp.getPath().replaceAll("/+$", "") + "/" + key, null, null);
            var connection = upload.toURL().openConnection();
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(60000);
            connection.setDoOutput(true);
            try (var out = connection.getOutputStream()) { out.write(content); }
            URI download = URI.create(http.toString().replaceAll("/+$", "") + "/" + key);
            var check = (HttpURLConnection) download.toURL().openConnection();
            check.setInstanceFollowRedirects(false);
            check.setConnectTimeout(10000);
            check.setReadTimeout(60000);
            try {
                if (check.getResponseCode() != 200) throw new IllegalStateException();
                var digest = MessageDigest.getInstance("SHA-512");
                long size = 0;
                byte[] buffer = new byte[65536];
                try (InputStream in = check.getInputStream()) {
                    for (int n; (n = in.read(buffer)) != -1;) {
                        size += n;
                        if (size > content.length) throw new IllegalStateException();
                        digest.update(buffer, 0, n);
                    }
                }
                if (size != content.length || !sha512.equals(HexFormat.of().formatHex(digest.digest())))
                    throw new IllegalStateException();
            } finally { check.disconnect(); }
            return download.toString();
        } catch (Exception error) {
            throw new IllegalArgumentException("FTP 上传或下载节点校验失败，请检查分发配置");
        }
    }
}
