package com.okx.app.facilitator;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Map;

/** Small HTTP abstraction that keeps the facilitator client easy to test and embed. */
@FunctionalInterface
public interface HttpExecutor {
    HttpResult execute(String method, URI uri, String body, Map<String, String> headers,
                       Duration timeout) throws IOException, InterruptedException;

    record HttpResult(int statusCode, String body) {}
}
