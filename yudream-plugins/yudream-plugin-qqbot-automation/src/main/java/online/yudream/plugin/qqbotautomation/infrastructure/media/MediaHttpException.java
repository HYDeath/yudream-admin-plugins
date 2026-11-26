package online.yudream.plugin.qqbotautomation.infrastructure.media;

import java.net.URI;

/** 保留平台状态与失败阶段，不向任务记录暴露带签名的查询参数。 */
public final class MediaHttpException extends IllegalStateException {
    private final int status;
    private final URI finalUri;

    MediaHttpException(URI uri, int status) {
        super(stage(uri) + "返回 HTTP " + status + "（" + uri.getHost() + uri.getPath() + "）：" + reason(status));
        this.status = status;
        this.finalUri = uri;
    }

    public int status() { return status; }
    URI finalUri() { return finalUri; }
    boolean allowsPageFallback() { return status == 403 || status == 412 || status == 429; }

    private static String stage(URI uri) {
        String path = uri.getPath();
        if (path.endsWith("/nav")) return "获取 B 站播放签名信息时";
        if (path.endsWith("/view") || path.contains("/view/detail") || path.endsWith("/pagelist")) return "获取 B 站视频信息时";
        if (path.endsWith("/playurl")) return "获取 B 站播放地址时";
        if (path.startsWith("/video/") || path.startsWith("/share/")) return "读取平台分享页时";
        return "请求平台媒体时";
    }

    private static String reason(int status) {
        return switch (status) {
            case 412, 429 -> "平台风控或请求频率限制，请稍后重试；此状态不代表内容已失效";
            case 401 -> "平台要求登录，请在媒体任务页检查平台登录态";
            case 403 -> "平台拒绝访问，可能存在权限、地区或风控限制";
            case 404, 410 -> "内容不存在或当前不可访问";
            default -> "平台请求失败，请稍后重试";
        };
    }
}
