package online.yudream.base.plugin.ymcl.interfaces.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Stores one encrypted snapshot so selection and credentials change atomically. */
public final class FtpChannelsController {
    private static final String KEY = "ymcl-ftp-channels";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final PluginSecretStore secrets;

    public FtpChannelsController(PluginSecretStore secrets) { this.secrets = secrets; }

    record Channel(String id, String name, String root, String download, String user, String secret) {
        @Override public String toString() { return "FTP channel " + id; }
        FtpDistribution.Settings settings() { return new FtpDistribution.Settings(root, download, user, secret); }
        Map<String,String> view() { return Map.of("id", id, "name", name, "root", root, "download", download, "user", user); }
    }
    record State(String revision, String active, List<Channel> channels) {
        Channel find(String id) {
            return channels.stream().filter(row -> row.id().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("渠道不存在，请刷新"));
        }
        Map<String,Object> view() {
            return Map.of("revision", revision, "active", active, "channels", channels.stream().map(Channel::view).toList());
        }
    }
    record Change(String action, String revision, String id, String name, String root, String download, String user, String secret) {
        @Override public String toString() { return "FTP channel change"; }
    }

    private State read() {
        var stored = secrets.get(KEY);
        if (stored.isEmpty()) return new State("", "", List.of());
        try { return JSON.readValue(stored.get(), State.class); }
        catch (IOException e) { throw new IllegalStateException("FTP 渠道读取失败"); }
    }

    synchronized FtpDistribution.Settings activeSettings() {
        var state = read();
        return state.active().isEmpty() ? null : state.find(state.active()).settings();
    }

    @PluginHttpEndpoint(method = "GET", path = "/v1/admin/ftp", permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public synchronized PluginHttpResponse list(PluginHttpRequest request) {
        return PluginHttpResponse.json(200, read().view());
    }

    @PluginHttpEndpoint(method = "POST", path = "/v1/admin/ftp", permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public synchronized PluginHttpResponse update(PluginHttpRequest request) {
        Change change;
        try {
            if (request.body() == null || request.body().length() > 8192) throw new IllegalArgumentException();
            change = JSON.readValue(request.body(), Change.class);
            if (change == null || change.id() == null || change.action() == null) throw new IllegalArgumentException();
        } catch (Exception e) { return YmclSessionController.errorResponse(400, "invalid_body", "渠道参数不完整"); }
        try {
            var state = read();
            if (!state.revision().equals(change.revision()))
                return YmclSessionController.errorResponse(409, "conflict", "渠道已变更，请刷新后重试");
            var next = apply(state, change);
            if (next != state) secrets.put(KEY, JSON.writeValueAsBytes(next));
            return PluginHttpResponse.json(200, next.view());
        } catch (IllegalArgumentException e) {
            return YmclSessionController.errorResponse(400, "invalid_channel", e.getMessage());
        } catch (Exception e) { return YmclSessionController.errorResponse(500, "ftp_failed", "渠道操作失败，请稍后重试"); }
    }

    private State apply(State state, Change change) {
        String id = change.id();
        var rows = new ArrayList<>(state.channels());
        String active = state.active();
        switch (change.action()) {
            case "select" -> {
                if (!id.isEmpty()) FtpDistribution.test(state.find(id).settings());
                active = id;
            }
            case "remove" -> {
                if (id.equals(active)) throw new IllegalArgumentException("请先停用当前渠道");
                rows.remove(state.find(id));
            }
            case "save", "test" -> {
                var old = id.isEmpty() ? null : state.find(id);
                String name = field(change.name(), 64);
                String root = field(change.root(), 512);
                String download = field(change.download(), 512);
                String user = field(change.user(), 128);
                String secret = change.secret();
                if (secret == null || secret.isEmpty()) {
                    if (old == null || !old.root().equals(root) || !old.user().equals(user))
                        throw new IllegalArgumentException("新增渠道或修改 FTP 地址、账号时请填写密码");
                    secret = old.secret();
                }
                if (secret.length() > 512 || secret.chars().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("FTP 密码格式错误");
                var channel = new Channel(old == null ? UUID.randomUUID().toString() : id, name, root, download, user, secret);
                FtpDistribution.test(channel.settings());
                if (change.action().equals("test")) return state;
                if (old != null) rows.set(rows.indexOf(old), channel);
                else rows.add(channel);
            }
            default -> throw new IllegalArgumentException("不支持的操作");
        }
        return new State(UUID.randomUUID().toString(), active, List.copyOf(rows));
    }

    private static String field(String value, int max) {
        if (value == null || value.isBlank() || value.length() > max || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("请完整填写名称、FTP 地址、下载地址与账号");
        return value.trim();
    }
}
