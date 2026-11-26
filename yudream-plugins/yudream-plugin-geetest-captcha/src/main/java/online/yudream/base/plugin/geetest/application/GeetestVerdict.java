package online.yudream.base.plugin.geetest.application;

/**
 * 二次校验判定结果。
 *
 * <p>三态而非布尔，因为「用户没过验证」与「极验服务不可达」在业务上必须分开处理：
 * 前者拒绝注册并计入失败，后者按官方建议放行（fail-open）并记降级票据。</p>
 */
public enum GeetestVerdict {

    /** 极验判定通过。 */
    PASS,
    /** 极验判定失败（含 sign_token 不对、票据过期、非法参数）。 */
    FAIL,
    /** 请求极验异常或非 200：超时、连接失败、5xx、响应无法解析。 */
    UNAVAILABLE;

    public boolean passed(String rawResult) {
        return "success".equalsIgnoreCase(rawResult);
    }

    /**
     * 由极验返回的 result 字段与服务可达性推导判定。
     *
     * @param reachable 是否拿到 HTTP 200 且能解析出 result 字段
     * @param result    极验返回的 result（success / fail）
     */
    public static GeetestVerdict of(boolean reachable, String result) {
        if (!reachable) {
            return UNAVAILABLE;
        }
        return "success".equalsIgnoreCase(result == null ? "" : result.trim()) ? PASS : FAIL;
    }
}
