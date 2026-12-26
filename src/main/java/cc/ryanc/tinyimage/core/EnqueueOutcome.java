package cc.ryanc.tinyimage.core;

public enum EnqueueOutcome {
    QUEUED,
    IN_PROGRESS,
    ALREADY_PROCESSED,
    UNSUPPORTED_MEDIA_TYPE,
    STORAGE_UNSUPPORTED,
    BELOW_MIN_SIZE,
    EXCLUDED,
    NOT_FOUND,
    NOT_CONFIGURED,
    DISABLED
}
