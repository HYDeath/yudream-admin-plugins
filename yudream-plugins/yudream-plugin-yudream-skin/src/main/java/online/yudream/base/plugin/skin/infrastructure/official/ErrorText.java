package online.yudream.base.plugin.skin.infrastructure.official;

/** 对外错误文案：异常没有 message 时按类型给出可读原因，绝不出现「…失败：null」。 */
public final class ErrorText {

    private ErrorText() {
    }

    /** service 为对端名称（如 "Microsoft"、"Xbox"、"Mojang"），用于「连接 X 超时」。 */
    public static String detail(Throwable error, String service) {
        String peer = service == null || service.isBlank() ? "" : service + " ";
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.net.http.HttpTimeoutException || cause instanceof java.net.SocketTimeoutException) {
                return "连接 " + peer + "超时";
            }
            if (cause instanceof java.net.UnknownHostException) {
                return "无法解析 " + peer + "服务地址";
            }
            if (cause instanceof java.net.ConnectException) {
                return "无法连接 " + peer + "服务";
            }
            if (cause instanceof InterruptedException) {
                return "请求被中断";
            }
            if (cause.getCause() == cause) break;
        }
        return message(error);
    }

    /** 异常自身的 message；为空时用异常类型名兜底。 */
    public static String message(Throwable error) {
        if (error == null) return "未知错误";
        String message = error.getMessage();
        if (message != null && !message.isBlank()) return message;
        Throwable cause = error.getCause();
        if (cause != null && cause != error && cause.getMessage() != null && !cause.getMessage().isBlank()) {
            return cause.getMessage();
        }
        return "操作失败（" + error.getClass().getSimpleName() + "）";
    }
}
