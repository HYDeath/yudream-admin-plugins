package online.yudream.base.plugin.bilibilitriple.risk;

public final class BiliFailure extends RuntimeException {
    /** B 站明确拒绝了这一次查询，多半是某个视频的问题。 */
    public static final String REJECTED = "rejected";
    /** 网络或 B 站服务暂时不通，过一会儿可以再试。 */
    public static final String UNREACHABLE = "unreachable";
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
