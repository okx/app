package com.okx.app.core;

public class PaymentException extends RuntimeException {
    private final String code;

    public PaymentException(String code, String message) {
        super(message);
        this.code = code;
    }

    public PaymentException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }

    /** The closest cross-implementation {@link AppErrorReason} for this Java-internal code. */
    public AppErrorReason reason() {
        return AppErrorReason.forCode(code);
    }
}
