package online.yudream.base.plugin.polls.application;

/** 业务对象不存在：HTTP 层映射为 404。 */
public final class NotFoundException extends RuntimeException {
    public NotFoundException(String message) {
        super(message);
    }
}
