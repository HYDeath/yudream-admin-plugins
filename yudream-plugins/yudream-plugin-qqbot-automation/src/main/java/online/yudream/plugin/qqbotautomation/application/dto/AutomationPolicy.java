package online.yudream.plugin.qqbotautomation.application.dto;

import java.util.List;

public record AutomationPolicy(String connectionId, String channelId, boolean enabled, boolean mediaEnabled,
                               String mediaProviderEndpoint, boolean joinVerificationEnabled,
                               List<String> approvedAnswers, List<String> rejectedAnswers, boolean aiFallbackEnabled,
                               boolean failClosed, String providerCode, String modelCode,
                               boolean riskMonitorEnabled, int riskBatchSize,
                               int riskAlertConfidence, boolean riskAlertGroup, boolean riskAlertAdmin,
                               List<String> riskAlertAdminUserIds,
                               boolean riskMuteEnabled, int riskMuteLowConfidence, long riskMuteLowSeconds,
                               int riskMuteHighConfidence, long riskMuteHighSeconds,
                               String riskAlertGroupChannelId, boolean muteCommandEnabled, List<MuteLevel> muteCommandLevels, CommunitySettings community, boolean websiteApprovalRequired, Boolean aiMentionOnly) {
    /** 兼容升级前的构造签名：「仅 @ 时响应」默认开启。 */
    public AutomationPolicy(String connectionId, String channelId, boolean enabled, boolean mediaEnabled,
                               String mediaProviderEndpoint, boolean joinVerificationEnabled,
                               List<String> approvedAnswers, List<String> rejectedAnswers, boolean aiFallbackEnabled,
                               boolean failClosed, String providerCode, String modelCode,
                               boolean riskMonitorEnabled, int riskBatchSize,
                               int riskAlertConfidence, boolean riskAlertGroup, boolean riskAlertAdmin,
                               List<String> riskAlertAdminUserIds,
                               boolean riskMuteEnabled, int riskMuteLowConfidence, long riskMuteLowSeconds,
                               int riskMuteHighConfidence, long riskMuteHighSeconds,
                               String riskAlertGroupChannelId, boolean muteCommandEnabled, List<MuteLevel> muteCommandLevels, CommunitySettings community, boolean websiteApprovalRequired) {
        this(connectionId, channelId, enabled, mediaEnabled, mediaProviderEndpoint, joinVerificationEnabled, approvedAnswers, rejectedAnswers, aiFallbackEnabled, failClosed, providerCode, modelCode, riskMonitorEnabled, riskBatchSize, riskAlertConfidence, riskAlertGroup, riskAlertAdmin, riskAlertAdminUserIds, riskMuteEnabled, riskMuteLowConfidence, riskMuteLowSeconds, riskMuteHighConfidence, riskMuteHighSeconds, riskAlertGroupChannelId, muteCommandEnabled, muteCommandLevels, community, websiteApprovalRequired, null);
    }

    public AutomationPolicy(String connectionId, String channelId, boolean enabled, boolean mediaEnabled,
                               String mediaProviderEndpoint, boolean joinVerificationEnabled,
                               List<String> approvedAnswers, List<String> rejectedAnswers, boolean aiFallbackEnabled,
                               boolean failClosed, String providerCode, String modelCode,
                               boolean riskMonitorEnabled, int riskBatchSize,
                               int riskAlertConfidence, boolean riskAlertGroup, boolean riskAlertAdmin,
                               List<String> riskAlertAdminUserIds,
                               boolean riskMuteEnabled, int riskMuteLowConfidence, long riskMuteLowSeconds,
                               int riskMuteHighConfidence, long riskMuteHighSeconds,
                               String riskAlertGroupChannelId, boolean muteCommandEnabled, List<MuteLevel> muteCommandLevels, CommunitySettings community) {
        this(connectionId, channelId, enabled, mediaEnabled, mediaProviderEndpoint, joinVerificationEnabled, approvedAnswers, rejectedAnswers, aiFallbackEnabled, failClosed, providerCode, modelCode, riskMonitorEnabled, riskBatchSize, riskAlertConfidence, riskAlertGroup, riskAlertAdmin, riskAlertAdminUserIds, riskMuteEnabled, riskMuteLowConfidence, riskMuteLowSeconds, riskMuteHighConfidence, riskMuteHighSeconds, riskAlertGroupChannelId, muteCommandEnabled, muteCommandLevels, community, false);
    }

    public AutomationPolicy {
        community = community == null ? CommunitySettings.defaults() : community;
        // 升级前保存的策略没有该字段，同样按开启处理。
        aiMentionOnly = aiMentionOnly == null || aiMentionOnly;
        muteCommandLevels = muteCommandLevels == null ? MuteLevel.defaults() : List.copyOf(muteCommandLevels);
    }


    /** 兼容升级前策略的构造签名。 */
    public AutomationPolicy(String connectionId, String channelId, boolean enabled, boolean mediaEnabled,
                               String mediaProviderEndpoint, boolean joinVerificationEnabled,
                               List<String> approvedAnswers, List<String> rejectedAnswers, boolean aiFallbackEnabled,
                               boolean failClosed, String providerCode, String modelCode,
                               boolean riskMonitorEnabled, int riskBatchSize,
                               int riskAlertConfidence, boolean riskAlertGroup, boolean riskAlertAdmin,
                               List<String> riskAlertAdminUserIds,
                               boolean riskMuteEnabled, int riskMuteLowConfidence, long riskMuteLowSeconds,
                               int riskMuteHighConfidence, long riskMuteHighSeconds,
                               String riskAlertGroupChannelId, boolean muteCommandEnabled, List<MuteLevel> muteCommandLevels) {
        this(connectionId, channelId, enabled, mediaEnabled, mediaProviderEndpoint, joinVerificationEnabled, approvedAnswers, rejectedAnswers, aiFallbackEnabled, failClosed, providerCode, modelCode, riskMonitorEnabled, riskBatchSize, riskAlertConfidence, riskAlertGroup, riskAlertAdmin, riskAlertAdminUserIds, riskMuteEnabled, riskMuteLowConfidence, riskMuteLowSeconds, riskMuteHighConfidence, riskMuteHighSeconds, riskAlertGroupChannelId, muteCommandEnabled, muteCommandLevels, CommunitySettings.defaults());
    }
    /** 旧策略缺少指令配置时保持关闭。 */
    public AutomationPolicy(String connectionId, String channelId, boolean enabled, boolean mediaEnabled,
                            String mediaProviderEndpoint, boolean joinVerificationEnabled,
                            List<String> approvedAnswers, List<String> rejectedAnswers, boolean aiFallbackEnabled,
                            boolean failClosed, String providerCode, String modelCode,
                            boolean riskMonitorEnabled, int riskBatchSize,
                            int riskAlertConfidence, boolean riskAlertGroup, boolean riskAlertAdmin,
                            List<String> riskAlertAdminUserIds,
                            boolean riskMuteEnabled, int riskMuteLowConfidence, long riskMuteLowSeconds,
                            int riskMuteHighConfidence, long riskMuteHighSeconds, String riskAlertGroupChannelId) {
        this(connectionId, channelId, enabled, mediaEnabled, mediaProviderEndpoint, joinVerificationEnabled,
                approvedAnswers, rejectedAnswers, aiFallbackEnabled, failClosed, providerCode, modelCode,
                riskMonitorEnabled, riskBatchSize, riskAlertConfidence, riskAlertGroup, riskAlertAdmin,
                riskAlertAdminUserIds, riskMuteEnabled, riskMuteLowConfidence, riskMuteLowSeconds,
                riskMuteHighConfidence, riskMuteHighSeconds, riskAlertGroupChannelId, false, MuteLevel.defaults());
    }

    public static final int DEFAULT_RISK_BATCH_SIZE = 20;
    public static final int DEFAULT_RISK_ALERT_CONFIDENCE = 80;
    public static final int DEFAULT_RISK_MUTE_LOW_CONFIDENCE = 70;
    public static final long DEFAULT_RISK_MUTE_LOW_SECONDS = 600;
    public static final int DEFAULT_RISK_MUTE_HIGH_CONFIDENCE = 90;
    public static final long DEFAULT_RISK_MUTE_HIGH_SECONDS = 86400;

    public static AutomationPolicy defaults(String connectionId, String channelId) {
        return new AutomationPolicy(connectionId, channelId, true, false, "", false,
                List.of(), List.of(), false, true, "", "",
                false, DEFAULT_RISK_BATCH_SIZE, DEFAULT_RISK_ALERT_CONFIDENCE, false, false, List.of(),
                false, DEFAULT_RISK_MUTE_LOW_CONFIDENCE, DEFAULT_RISK_MUTE_LOW_SECONDS,
                DEFAULT_RISK_MUTE_HIGH_CONFIDENCE, DEFAULT_RISK_MUTE_HIGH_SECONDS, "");
    }

    public static AutomationPolicy connectionDefaults(String connectionId) {
        return defaults(connectionId, "");
    }

    /** 兼容旧调用方的 12 参构造：风险监测字段全部取默认值（关闭）。 */
    public AutomationPolicy(String connectionId, String channelId, boolean enabled, boolean mediaEnabled,
                            String mediaProviderEndpoint, boolean joinVerificationEnabled,
                            List<String> approvedAnswers, List<String> rejectedAnswers, boolean aiFallbackEnabled,
                            boolean failClosed, String providerCode, String modelCode) {
        this(connectionId, channelId, enabled, mediaEnabled, mediaProviderEndpoint, joinVerificationEnabled,
                approvedAnswers, rejectedAnswers, aiFallbackEnabled, failClosed, providerCode, modelCode,
                false, DEFAULT_RISK_BATCH_SIZE, DEFAULT_RISK_ALERT_CONFIDENCE, false, false, List.of(),
                false, DEFAULT_RISK_MUTE_LOW_CONFIDENCE, DEFAULT_RISK_MUTE_LOW_SECONDS,
                DEFAULT_RISK_MUTE_HIGH_CONFIDENCE, DEFAULT_RISK_MUTE_HIGH_SECONDS, "");
    }

    /** 兼容旧调用方的 23 参构造：告警群沿用空值。 */
    public AutomationPolicy(String connectionId, String channelId, boolean enabled, boolean mediaEnabled,
                            String mediaProviderEndpoint, boolean joinVerificationEnabled,
                            List<String> approvedAnswers, List<String> rejectedAnswers, boolean aiFallbackEnabled,
                            boolean failClosed, String providerCode, String modelCode,
                            boolean riskMonitorEnabled, int riskBatchSize,
                            int riskAlertConfidence, boolean riskAlertGroup, boolean riskAlertAdmin,
                            List<String> riskAlertAdminUserIds,
                            boolean riskMuteEnabled, int riskMuteLowConfidence, long riskMuteLowSeconds,
                            int riskMuteHighConfidence, long riskMuteHighSeconds) {
        this(connectionId, channelId, enabled, mediaEnabled, mediaProviderEndpoint, joinVerificationEnabled,
                approvedAnswers, rejectedAnswers, aiFallbackEnabled, failClosed, providerCode, modelCode,
                riskMonitorEnabled, riskBatchSize, riskAlertConfidence, riskAlertGroup, riskAlertAdmin,
                riskAlertAdminUserIds, riskMuteEnabled, riskMuteLowConfidence, riskMuteLowSeconds,
                riskMuteHighConfidence, riskMuteHighSeconds, "");
    }

    /** 按置信度选择禁言时长（秒）；未达低档阈值返回 0 表示不禁言。 */
    public long muteSecondsForConfidence(int confidence) {
        if (confidence >= riskMuteHighConfidence) {
            return riskMuteHighSeconds;
        }
        if (confidence >= riskMuteLowConfidence) {
            return riskMuteLowSeconds;
        }
        return 0;
    }
}
