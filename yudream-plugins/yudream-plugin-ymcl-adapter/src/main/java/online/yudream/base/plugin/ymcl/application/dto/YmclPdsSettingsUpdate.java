package online.yudream.base.plugin.ymcl.application.dto;

import java.util.List;

/** 空密钥保留已有值；删除必须显式传 clear 标记。 */
public record YmclPdsSettingsUpdate(
        Boolean enabled, String domainId, String driveId, String parentFileId, String folderName,
        String publicOrigin, Long maxObjectBytes, List<String> additionalSourceHosts,
        String apiKey, Boolean clearApiKey, Proxy proxy) {
    public record Proxy(Boolean enabled, String auth, Integer maxPending,
                        String curseforgeApiKey, Boolean clearCurseforgeApiKey) {
        @Override public String toString() { return "Proxy[redacted]"; }
    }

    @Override public String toString() { return "YmclPdsSettingsUpdate[redacted]"; }
}
