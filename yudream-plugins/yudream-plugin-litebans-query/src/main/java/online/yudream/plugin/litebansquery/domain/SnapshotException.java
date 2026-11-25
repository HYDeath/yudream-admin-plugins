package online.yudream.plugin.litebansquery.domain;

import java.util.Map;

public final class SnapshotException extends RuntimeException {
    private final int status;
    private final String code;
    private final Map<String, Object> details;

    public SnapshotException(int status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public SnapshotException(int status, String code, String message, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public int status() { return status; }
    public String code() { return code; }
    public Map<String, Object> details() { return details; }

    public static SnapshotException invalid(String message) {
        return new SnapshotException(400, "INVALID_IMPORT", message);
    }
}
