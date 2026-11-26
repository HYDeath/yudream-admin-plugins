package online.yudream.base.plugin.ymcl.application.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.ymcl.application.dto.YmclPdsSettingsUpdate;
import online.yudream.base.plugin.ymcl.infrastructure.pds.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 一份加密配置原子保存凭据与目标；成功后替换工作线程，控制器逐次取得当前运行态。 */
public final class YmclPdsSettingsService implements AutoCloseable {
    private static final String KEY = "pds/settings";
    private static final String PREFIX = "YUDREAM_YMCL_PDS_";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> KEYS = Set.of(PREFIX + "ENABLED", PREFIX + "DOMAIN_ID", PREFIX + "DRIVE_ID",
            PREFIX + "PARENT_FILE_ID", PREFIX + "FOLDER_NAME", PREFIX + "PUBLIC_ORIGIN", PREFIX + "API_KEY",
            PREFIX + "MAX_OBJECT_BYTES", PREFIX + "SOURCE_HOSTS", "YUDREAM_YMCL_PROXY_ENABLED",
            "YUDREAM_YMCL_PROXY_AUTH", "YUDREAM_YMCL_PROXY_MAX_PENDING", "YUDREAM_YMCL_CURSEFORGE_API_KEY");
    private final PluginSecretStore secrets;
    private final PluginDocumentStore documents;
    private final PluginFileStore files;
    private final YmclPdsRequestStats requestStats;
    private volatile Runtime current;
    private boolean started;
    private boolean closed;

    public YmclPdsSettingsService(PluginSecretStore secrets, PluginDocumentStore documents, PluginFileStore files) {
        this(secrets, documents, files, System.getenv());
    }

    public YmclPdsSettingsService(PluginSecretStore secrets, PluginDocumentStore documents,
                                  PluginFileStore files, Map<String, String> environment) {
        this.secrets = secrets;
        this.documents = documents;
        this.files = files;
        this.requestStats = new YmclPdsRequestStats(documents);
        Map<String, String> values = secrets.get(KEY).map(bytes -> {
            try { return JSON.readValue(bytes, new TypeReference<Map<String, String>>() {}); }
            catch (Exception e) { throw new IllegalStateException("无法读取已保存的 PDS 配置"); }
        }).orElseGet(() -> {
            Map<String, String> fallback = new LinkedHashMap<>();
            for (String key : KEYS) if (environment.containsKey(key)) fallback.put(key, environment.get(key));
            if (!fallback.containsKey(PREFIX + "ENABLED")) {
                fallback.put(PREFIX + "ENABLED", String.valueOf(YmclPdsConfig.fromEnvironment(fallback).enabled()));
            }
            return fallback;
        });
        current = create(values);
    }

    public Runtime current() { return current; }

    public synchronized void start() {
        if (closed || started) return;
        started = true;
        requestStats.start();
        current.start();
    }

    public synchronized Map<String, Object> save(YmclPdsSettingsUpdate update) {
        if (closed) throw new IllegalStateException("PDS 配置服务已停用");
        Map<String, String> values = new LinkedHashMap<>(current.values);
        flag(values, PREFIX + "ENABLED", update.enabled());
        text(values, PREFIX + "DOMAIN_ID", update.domainId(), 63);
        text(values, PREFIX + "DRIVE_ID", update.driveId(), 128);
        text(values, PREFIX + "PARENT_FILE_ID", update.parentFileId(), 256);
        text(values, PREFIX + "FOLDER_NAME", update.folderName(), 128);
        text(values, PREFIX + "PUBLIC_ORIGIN", update.publicOrigin(), 2048);
        number(values, PREFIX + "MAX_OBJECT_BYTES", update.maxObjectBytes());
        if (update.additionalSourceHosts() != null) {
            if (update.additionalSourceHosts().size() > 64 || update.additionalSourceHosts().stream()
                    .anyMatch(host -> host == null || host.length() > 253 || host.contains(","))) {
                throw new IllegalArgumentException("额外下载域名最多 64 个，每项填写一个完整域名");
            }
            values.put(PREFIX + "SOURCE_HOSTS", String.join(",", update.additionalSourceHosts()));
        }
        credential(values, PREFIX + "API_KEY", update.apiKey(), update.clearApiKey());
        if (update.proxy() != null) {
            var proxy = update.proxy();
            flag(values, "YUDREAM_YMCL_PROXY_ENABLED", proxy.enabled());
            text(values, "YUDREAM_YMCL_PROXY_AUTH", proxy.auth(), 16);
            number(values, "YUDREAM_YMCL_PROXY_MAX_PENDING", proxy.maxPending());
            credential(values, "YUDREAM_YMCL_CURSEFORGE_API_KEY", proxy.curseforgeApiKey(), proxy.clearCurseforgeApiKey());
        }
        var pds = YmclPdsConfig.fromEnvironment(values);
        if (pds.enabledSetting() && !pds.enabled()) {
            throw new IllegalArgumentException("启用 PDS 前请填写企业代码、空间 ID 和 PDS API Key");
        }
        if (pds.enabledSetting() && pds.publicOrigin().isBlank()) {
            throw new IllegalArgumentException("请填写启动器可访问的本站公开地址");
        }
        Runtime replacement = create(values);
        try {
            // 配置与两个密钥处于同一加密值，写失败不会让运行态或凭据部分更新。
            secrets.put(KEY, JSON.writeValueAsBytes(values));
        } catch (Exception e) {
            replacement.close();
            throw new IllegalStateException("PDS 配置保存失败，请稍后重试");
        }
        Runtime previous = current;
        previous.close();
        current = replacement;
        if (started) replacement.start();
        return replacement.publicView();
    }

    private Runtime create(Map<String, String> values) {
        var pds = YmclPdsConfig.fromEnvironment(values);
        var proxy = YmclResourceProxyConfig.fromEnvironment(values);
        var mirrors = pds.enabled()
                ? new YmclPdsMirrorService(documents, files, new YmclPdsClient(pds),
                        new YmclSourceDownloader(pds.sourceHosts(), pds.maxObjectBytes()),
                        pds.targetId(), pds.maxObjectBytes(), pds.publicOrigin(), requestStats)
                : new YmclPdsMirrorService(documents, files, null, null,
                        pds.targetId(), pds.maxObjectBytes(), pds.publicOrigin(), requestStats);
        try {
            boolean active = proxy.enabled() && pds.enabled();
            var resources = new YmclResourceProxyService(documents, mirrors,
                    active ? new YmclResourceCatalogClient(proxy) : null,
                    active ? new YmclSourceDownloader(pds.sourceHosts(), pds.maxObjectBytes()) : null,
                    pds.targetId(), pds.maxObjectBytes(), proxy.maxPending());
            return new Runtime(Map.copyOf(values), pds, proxy, mirrors, resources);
        } catch (RuntimeException e) { mirrors.close(); throw e; }
    }

    private static void text(Map<String, String> values, String key, String value, int limit) {
        if (value == null) return;
        if (value.length() > limit || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("配置字段过长或包含控制字符");
        }
        values.put(key, value.trim());
    }

    private static void flag(Map<String, String> values, String key, Boolean value) {
        if (value != null) values.put(key, value.toString());
    }

    private static void number(Map<String, String> values, String key, Number value) {
        if (value != null) values.put(key, value.toString());
    }

    private static void credential(Map<String, String> values, String key, String value, Boolean clear) {
        if (Boolean.TRUE.equals(clear)) {
            if (value != null && !value.isBlank()) throw new IllegalArgumentException("不能同时填写和清除同一密钥");
            values.remove(key);
        } else if (value != null && !value.isBlank()) {
            text(values, key, value, 8192);
        }
    }

    @Override public synchronized void close() {
        closed = true;
        current.close();
        requestStats.close();
    }

    public static final class Runtime implements AutoCloseable {
        private final Map<String, String> values;
        private final YmclPdsConfig pds;
        private final YmclResourceProxyConfig proxy;
        private final YmclPdsMirrorService mirrors;
        private final YmclResourceProxyService resources;

        private Runtime(Map<String, String> values, YmclPdsConfig pds, YmclResourceProxyConfig proxy,
                        YmclPdsMirrorService mirrors, YmclResourceProxyService resources) {
            this.values = values;
            this.pds = pds;
            this.proxy = proxy;
            this.mirrors = mirrors;
            this.resources = resources;
        }

        public YmclPdsMirrorService mirrors() { return mirrors; }
        public YmclResourceProxyService resources() { return resources; }
        public String auth() { return proxy.auth(); }

        public Map<String, Object> publicView() {
            Map<String, Object> view = new LinkedHashMap<>(pds.publicView());
            view.put("storageEnabled", pds.enabledSetting());
            String hosts = values.getOrDefault(PREFIX + "SOURCE_HOSTS", "");
            view.put("additionalSourceHosts", List.of(hosts.split(",")).stream()
                    .map(String::trim).filter(host -> !host.isEmpty()).toList());
            Map<String, Object> proxyView = new LinkedHashMap<>(proxy.publicView());
            proxyView.put("active", resources.enabled());
            view.put("proxy", proxyView);
            return view;
        }

        private void start() { mirrors.start(); resources.start(); }
        @Override public void close() { resources.close(); mirrors.close(); }
    }
}
