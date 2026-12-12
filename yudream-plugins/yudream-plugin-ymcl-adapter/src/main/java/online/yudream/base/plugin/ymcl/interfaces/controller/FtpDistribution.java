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
final class FtpDistribution implements AutoCloseable {
    private final FTPClient ftp = new FTPClient();
    private final java.util.Set<String> uploaded = new java.util.LinkedHashSet<>();
    private final String folder = java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai"))
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-" + UUID.randomUUID().toString().substring(0, 12);
    private final URI download;
    private boolean created;
    private boolean committed;

    record Settings(String root, String download, String user, String password) {
        @Override public String toString() { return "FTP distribution settings"; }
    }

    FtpDistribution(Settings settings) {
        URI endpoint = root(settings.root(), "ftp");
        download = root(settings.download(), "https").resolve(folder + "/");
        try {
            ftp.setControlEncoding("UTF-8");
            ftp.setConnectTimeout(10000);
            ftp.setDefaultTimeout(60000);
            ftp.setDataTimeout(Duration.ofSeconds(60));
            ftp.connect(publicAddress(endpoint), endpoint.getPort() < 0 ? 21 : endpoint.getPort());
            if (!ftp.login(settings.user(), settings.password())) throw new IllegalArgumentException("FTP 登录失败，请核对账号和密码");
            if (!ftp.changeWorkingDirectory(endpoint.getPath()) || !ftp.setFileType(FTP.BINARY_FILE_TYPE))
                throw new IllegalArgumentException("FTP 根目录不可用，请核对登录后的路径");
            ftp.enterLocalPassiveMode();
            if (!ftp.makeDirectory(folder)) throw new IllegalArgumentException("FTP 无法新建发布目录，请检查写权限");
            created = true;
        } catch (IOException | RuntimeException e) {
            close();
            if (e instanceof IllegalArgumentException invalid) throw invalid;
            throw new IllegalArgumentException("无法连接 FTP 服务器，请检查地址与端口");
        }
    }

    String publish(InputStream content, long size, String hash) {
        if (!hash.matches("[0-9a-f]{128}")) throw new IllegalArgumentException("发布文件摘要无效");
        String key = folder + "/" + hash;
        URI url = download.resolve(hash);
        if (uploaded.add(key)) {
            try {
                if (!ftp.storeFile(key, content)) throw new IOException();
                verify(url, hash, size);
            } catch (Exception error) {
                throw new IllegalArgumentException("文件上传或 HTTPS 回读校验失败，请核对目录映射与被动模式");
            }
        }
        return url.toString();
    }

    void commit() { committed = true; }

    @Override public void close() {
        if (!ftp.isConnected()) return;
        boolean cleaned = true;
        try {
            if (created && !committed) {
                for (String key : uploaded) cleaned &= ftp.deleteFile(key);
                cleaned &= ftp.removeDirectory(folder);
            }
        } catch (IOException e) { cleaned = false; }
        finally {
            try { ftp.disconnect(); } catch (IOException ignored) { }
        }
        if (!cleaned) throw new IllegalArgumentException("请核对 FTP 临时目录清理结果：" + folder);
    }

    static void test(Settings settings) {
        byte[] bytes = UUID.randomUUID().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (var upload = new FtpDistribution(settings)) {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(bytes));
            upload.publish(new java.io.ByteArrayInputStream(bytes), bytes.length, hash);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static java.net.InetAddress publicAddress(URI endpoint) throws IOException {
        var addresses = java.net.InetAddress.getAllByName(endpoint.getHost());
        for (var address : addresses) {
            if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress() || address.isMulticastAddress()
                    || (address.getAddress().length == 16 && (address.getAddress()[0] & 0xfe) == 0xfc))
                throw new IllegalArgumentException("分发渠道必须使用公网地址");
        }
        return addresses[0];
    }

    private static URI root(String value, String scheme) {
        try {
            URI uri = URI.create(value.replaceAll("/+$", "") + "/");
            if (scheme.equals(uri.getScheme()) && uri.getHost() != null && uri.getPort() != 0 && uri.getPort() <= 65535
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                    && uri.getRawPath().matches("/[a-zA-Z0-9_./~-]*") && !uri.getPath().contains("..")) return uri;
        } catch (IllegalArgumentException ignored) { }
        throw new IllegalArgumentException("请检查 " + scheme + " 地址及目录格式");
    }

    private static void verify(URI download, String hash, long size) throws Exception {
        publicAddress(download);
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
