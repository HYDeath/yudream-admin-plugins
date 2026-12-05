package online.yudream.base.plugin.skin.application.service;

/**
 * 按名称或 UUID 找不到角色。仍是 {@link IllegalArgumentException}，既有调用方的捕获语义不变；
 * HTTP 层据此返回 404，而不是把「不存在」当成状态冲突（409）。
 */
public class SkinPlayerNotFoundException extends IllegalArgumentException {

    public SkinPlayerNotFoundException(String nameOrUuid) {
        super("角色不存在：" + nameOrUuid);
    }
}
