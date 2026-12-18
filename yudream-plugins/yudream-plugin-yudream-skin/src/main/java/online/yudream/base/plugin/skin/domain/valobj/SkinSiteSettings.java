package online.yudream.base.plugin.skin.domain.valobj;

public record SkinSiteSettings(
        Integer maxPlayersPerUser,
        Boolean allowPublicUpload,
        String siteNotice
) {
    /** 每个官网账号最多两个游戏 ID（主号 + 一个小号）；后台设置只能更严，0 表示按此上限。 */
    public static final int MAX_GAME_IDS = 2;

    public static SkinSiteSettings defaults() {
        return new SkinSiteSettings(MAX_GAME_IDS, true, "");
    }

    public int safeMaxPlayersPerUser() {
        return maxPlayersPerUser == null || maxPlayersPerUser <= 0 ? MAX_GAME_IDS : Math.min(MAX_GAME_IDS, maxPlayersPerUser);
    }

    public boolean publicUploadEnabled() {
        return allowPublicUpload == null || allowPublicUpload;
    }
}
