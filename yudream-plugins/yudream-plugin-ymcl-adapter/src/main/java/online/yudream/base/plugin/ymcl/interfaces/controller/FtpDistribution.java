package online.yudream.base.plugin.ymcl.interfaces.controller;

import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;

/** Publishes to a private FTP root and verifies the public download before returning the URL. */
final class FtpDistribution {
    private FtpDistribution() {}

    record Settings(String root, String download, String user, String password) {
        @Override public String toString() { return "FTP distribution settings"; }
    }

    static Settings settings() {
        var properties = new java.util.Properties();
        var file = java.nio.file.Path.of("config", "ymcl-distribution.properties");
        if (java.nio.file.Files.exists(file)) {
            try (var input = java.nio.file.Files.newBufferedReader(file)) { properties.load(input); }
            catch (IOException error) { throw new IllegalArgumentException("无法读取 FTP 分发配置"); }
        }
        java.util.function.Function<String, String> value = key -> System.getenv().getOrDefault(key, properties.getProperty(key));
        String root = value.apply("YMCL_FTP_ROOT");
        if (root == null || root.isBlank()) return null;
        return new Settings(root, value.apply("YMCL_DOWNLOAD_ROOT"), value.apply("YMCL_FTP_USER"), value.apply("YMCL_FTP_PASSWORD"));
    }

    static String publish(Settings settings, InputStream content, long size, String hash) {

        FTPClient ftp = new FTPClient();
        String key = hash + "-" + UUID.randomUUID();
        boolean uploading = false;
        try {
            URI endpoint = root(settings.root(), "ftp");
            URI download = root(settings.download(), "https", "http").resolve(key);
            ftp.setConnectTimeout(10000);
            ftp.setDefaultTimeout(60000);
            ftp.setDataTimeout(Duration.ofSeconds(60));
            ftp.connect(endpoint.getHost(), endpoint.getPort() < 0 ? 21 : endpoint.getPort());
            if (!ftp.login(settings.user(), settings.password())
                    || !ftp.changeWorkingDirectory(endpoint.getPath())
                    || !ftp.setFileType(FTP.BINARY_FILE_TYPE)) throw new IOException();
            ftp.enterLocalPassiveMode();
            uploading = true;
            if (!ftp.storeFile(key, content)) throw new IOException();
            verify(download, hash, size);
            return download.toString();
        } catch (Exception error) {
            if (uploading) {
                try { ftp.deleteFile(key); } catch (IOException ignored) { }
            }
            throw new IllegalArgumentException("FTP 上传或下载节点校验失败，请检查分发配置");
        } finally {
            if (ftp.isConnected()) {
                try { ftp.disconnect(); } catch (IOException ignored) { }
            }
        }
    }

    private static URI root(String value, String... schemes) {
        URI uri = URI.create(value.replaceAll("/+$", "") + "/");
        if (!java.util.List.of(schemes).contains(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException();
        }
        return uri;
    }

    private static void verify(URI download, String hash, long size) throws Exception {
        var check = (HttpURLConnection) download.toURL().openConnection();
        check.setInstanceFollowRedirects(false);
        check.setConnectTimeout(10000);
        check.setReadTimeout(60000);
        try {
            if (check.getResponseCode() != 200) throw new IOException();
            var digest = MessageDigest.getInstance("SHA-512");
            long received = 0;
            byte[] buffer = new byte[65536];
            try (InputStream in = check.getInputStream()) {
                for (int n; (n = in.read(buffer)) != -1;) {
                    received += n;
                    if (received > size) throw new IOException();
                    digest.update(buffer, 0, n);
                }
            }
            if (received != size || !hash.equals(HexFormat.of().formatHex(digest.digest()))) throw new IOException();
        } finally { check.disconnect(); }
    }
}
