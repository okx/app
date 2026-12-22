package com.okx.app.transport.jakarta;

/** APP/1 HTTP binding header names. */
public final class AppHeaders {
    public static final String CHALLENGE = "WWW-Authenticate";
    public static final String AUTHORIZATION = "Authorization";
    public static final String PAYMENT_RECEIPT = "Payment-Receipt";
    public static final String APP_ACCESS = "APP-Access";

    /** @deprecated pre-APP/1 draft compatibility only. */
    @Deprecated
    public static final String OFFER = "X-APP-Offer";
    /** @deprecated pre-APP/1 draft compatibility only. */
    @Deprecated
    public static final String MANDATE = "X-APP-Mandate";
    /** @deprecated pre-APP/1 draft compatibility only. */
    @Deprecated
    public static final String RECEIPT = "X-APP-Receipt";
    /** @deprecated pre-APP/1 draft compatibility only. */
    @Deprecated
    public static final String ACCESS = "X-APP-Access";

    private AppHeaders() {}
}
