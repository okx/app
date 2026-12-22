package com.okx.app.transport.jakarta;

import com.okx.app.protocol.access.AccessProof;
import jakarta.servlet.http.HttpServletRequest;

/** Optional persistent-access validation hook for subscription and channel routes. */
@FunctionalInterface
public interface AccessVerifier {
    boolean verify(AccessProof proof, ProtectedRoute route, HttpServletRequest request);

    /** Current APP-Access proof hook. Implementations must fail closed by default. */
    default boolean verifyCanonical(String encodedProof, ProtectedRoute route,
                                    HttpServletRequest request) {
        return false;
    }
}
