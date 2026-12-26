package cc.ryanc.tinyimage.provider;

import lombok.Getter;

@Getter
public class CompressionException extends RuntimeException {

    private final String code;

    private final ErrorScope scope;

    public CompressionException(String code, ErrorScope scope, String message) {
        super(message);
        this.code = code;
        this.scope = scope;
    }

    public CompressionException(String code, ErrorScope scope, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.scope = scope;
    }

    public enum ErrorScope {
        JOB,
        ATTACHMENT
    }
}
