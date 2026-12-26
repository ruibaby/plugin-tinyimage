package cc.ryanc.tinyimage.provider;

public final class CompressionErrorCodes {

    public static final String NOT_CONFIGURED = "not_configured";
    public static final String SECRET_MISSING = "secret_missing";
    public static final String SECRET_INVALID = "secret_invalid";
    public static final String SECRET_READ_FAILED = "secret_read_failed";
    public static final String INVALID_CONFIG = "invalid_config";
    public static final String PROVIDER_UNAVAILABLE = "provider_unavailable";
    public static final String INVALID_API_KEY = "invalid_api_key";
    public static final String QUOTA_EXHAUSTED = "quota_exhausted";
    public static final String RATE_LIMITED = "rate_limited";
    public static final String UNSUPPORTED_MEDIA_TYPE = "unsupported_media_type";
    public static final String FILE_TOO_LARGE = "file_too_large";
    public static final String INVALID_IMAGE = "invalid_image";
    public static final String FORMAT_CHANGED = "format_changed";
    public static final String RESULT_EXPIRED = "result_expired";
    public static final String UPSTREAM_UNAVAILABLE = "upstream_unavailable";
    public static final String NETWORK_ERROR = "network_error";
    public static final String FILE_NOT_FOUND = "file_not_found";
    public static final String PATH_UNSAFE = "path_unsafe";
    public static final String STORAGE_UNSUPPORTED = "storage_unsupported";
    public static final String FILE_IO = "file_io";
    public static final String DISK_SPACE_LOW = "disk_space_low";
    public static final String ATTACHMENT_CHANGED = "attachment_changed";
    public static final String ATTACHMENT_NOT_FOUND = "attachment_not_found";
    public static final String BACKUP_NOT_FOUND = "backup_not_found";
    public static final String RESTORE_IN_PROGRESS = "restore_in_progress";
    public static final String QUEUE_HALTED = "queue_halted";
    public static final String CANCELLED = "cancelled";
    public static final String UNKNOWN = "unknown";

    private CompressionErrorCodes() {}

    public static boolean isCircuitBreakerError(String code) {
        if (code == null) {
            return false;
        }
        return switch (code) {
            case INVALID_API_KEY,
                    QUOTA_EXHAUSTED,
                    NOT_CONFIGURED,
                    SECRET_MISSING,
                    SECRET_INVALID,
                    SECRET_READ_FAILED,
                    INVALID_CONFIG,
                    PROVIDER_UNAVAILABLE -> true;
            default -> false;
        };
    }

    public static boolean isRetryableRateLimit(String code) {
        return RATE_LIMITED.equals(code);
    }
}
