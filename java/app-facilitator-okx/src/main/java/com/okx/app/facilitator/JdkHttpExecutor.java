package com.okx.app.facilitator;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/** JDK 17 HTTP implementation used by default. */
public final class JdkHttpExecutor implements HttpExecutor {
    private final HttpClient client;

    public JdkHttpExecutor(HttpClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public HttpResult execute(String method, URI uri, String body, Map<String, String> headers,
                              Duration timeout) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(timeout);
        if ("POST".equals(method)) {
            request.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body,
                    StandardCharsets.UTF_8));
        } else if ("GET".equals(method)) {
            request.GET();
        } else {
            throw new IOException("unsupported HTTP method: " + method);
        }
        headers.forEach(request::header);
        HttpResponse<String> response = client.send(request.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new HttpResult(response.statusCode(), response.body());
    }
}
