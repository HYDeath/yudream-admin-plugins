package online.yudream.base.plugin.skin.application.service;

/** 角色名释放被 {@link online.yudream.base.plugin.skin.api.PluginSkinPlayerReleaseGuard} 阻止。 */
public class SkinPlayerReleaseBlockedException extends IllegalStateException {

    private final int status;
    private final String code;

    public SkinPlayerReleaseBlockedException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }
}
