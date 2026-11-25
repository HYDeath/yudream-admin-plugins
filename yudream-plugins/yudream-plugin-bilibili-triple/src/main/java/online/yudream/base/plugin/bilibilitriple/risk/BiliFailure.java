package online.yudream.base.plugin.bilibilitriple.risk;

public final class BiliFailure extends RuntimeException {
    private final String kind;
    private final int status;
    private final long retry;
    public BiliFailure(String kind, int status, String message, long retry) {
        super(message); this.kind = kind; this.status = status; this.retry = retry;
    }
    public String kind() { return kind; }
    public int status() { return status; }
    public long retry() { return retry; }
    public static BiliFailure expired() { return new BiliFailure("expired", 401, "B站会话已过期，请重新扫码", 0); }
}
