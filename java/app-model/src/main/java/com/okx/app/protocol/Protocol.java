package com.okx.app.protocol;

import java.util.Objects;

/** APP/1 wire constants and lightweight model guards. */
public final class Protocol {
    public static final String VERSION = "app/1";

    private Protocol() {}

    public static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    public static <T> T required(T value, String field) {
        return Objects.requireNonNull(value, field + " must not be null");
    }

    public static String amount(String value, String field) {
        required(value, field);
        if (!value.matches("[0-9]+")) {
            throw new IllegalArgumentException(field + " must be an unsigned decimal string");
        }
        return value;
    }
}
