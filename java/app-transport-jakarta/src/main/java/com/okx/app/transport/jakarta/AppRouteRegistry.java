package com.okx.app.transport.jakarta;

import jakarta.servlet.http.HttpServletRequest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Immutable method/path registry with consistent path normalization. */
public final class AppRouteRegistry {
    private final Map<String, ProtectedRoute> routes;

    public AppRouteRegistry(List<ProtectedRoute> routes) {
        Map<String, ProtectedRoute> result = new LinkedHashMap<>();
        for (ProtectedRoute route : routes) {
            String key = key(route.method(), route.path());
            if (result.putIfAbsent(key, route) != null) {
                throw new IllegalArgumentException("duplicate APP route: " + key);
            }
        }
        this.routes = Map.copyOf(result);
    }

    public Optional<ProtectedRoute> find(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return Optional.ofNullable(routes.get(key(request.getMethod(), path)));
    }

    public Optional<ProtectedRoute> find(String method, String path) {
        return Optional.ofNullable(routes.get(key(method, path)));
    }

    private static String key(String method, String path) {
        return method.toUpperCase(Locale.ROOT) + " " + normalizePath(path);
    }

    /** Old PaymentProcessor semantics only: no decoding or matrix-parameter policy. */
    private static String normalizePath(String uri) {
        if (uri == null || uri.isEmpty()) return "/";
        String path = uri;
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        int fragment = path.indexOf('#');
        if (fragment >= 0) path = path.substring(0, fragment);
        StringBuilder normalized = new StringBuilder(path.length());
        char previous = 0;
        for (int i = 0; i < path.length(); i++) {
            char current = path.charAt(i);
            if (current == '/' && previous == '/') continue;
            normalized.append(current);
            previous = current;
        }
        path = normalized.toString();
        if (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path.isEmpty() ? "/" : path;
    }
}
