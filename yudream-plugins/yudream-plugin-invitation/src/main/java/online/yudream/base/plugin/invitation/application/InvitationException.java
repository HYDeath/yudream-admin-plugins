package online.yudream.base.plugin.invitation.application;

/** 可直接展示给玩家的业务错误。 */
public final class InvitationException extends RuntimeException {
    private final int status;

    public InvitationException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
