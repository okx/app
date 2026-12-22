package com.okx.app.transport.jakarta;

import com.okx.app.core.AppErrorReason;
import com.okx.app.core.AppChallengeSigner;
import com.okx.app.core.OfferHasher;
import com.okx.app.core.PaymentContext;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentService;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.PaymentChallenge;
import com.okx.app.protocol.PaymentCredentialEnvelope;
import com.okx.app.protocol.access.AccessProof;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.Objects;

/** Jakarta Servlet 6 transport for APP/1 protected routes. */
public final class AppPaymentFilter implements Filter {
    private final AppRouteRegistry routes;
    private final PaymentService payments;
    private final OfferHasher offerHasher;
    private final AppHeaderCodec codec;
    private final AccessVerifier accessVerifier;
    private final CanonicalAppCodec canonical;
    private final PendingPaymentPolicy pendingPayments;

    public AppPaymentFilter(AppRouteRegistry routes, PaymentService payments,
                            OfferHasher offerHasher) {
        this(routes, payments, offerHasher, new AppHeaderCodec(), null,
                AppChallengeSigner.ephemeral(), PendingPaymentPolicy.disabled());
    }

    public AppPaymentFilter(AppRouteRegistry routes, PaymentService payments,
                            OfferHasher offerHasher, AppHeaderCodec codec,
                            AccessVerifier accessVerifier) {
        this(routes, payments, offerHasher, codec, accessVerifier,
                AppChallengeSigner.ephemeral(), PendingPaymentPolicy.disabled());
    }

    public AppPaymentFilter(AppRouteRegistry routes, PaymentService payments,
                            OfferHasher offerHasher, AppHeaderCodec codec,
                            AccessVerifier accessVerifier, AppChallengeSigner challengeSigner) {
        this(routes, payments, offerHasher, codec, accessVerifier, challengeSigner,
                PendingPaymentPolicy.disabled());
    }

    public AppPaymentFilter(AppRouteRegistry routes, PaymentService payments,
                            OfferHasher offerHasher, AppHeaderCodec codec,
                            AccessVerifier accessVerifier, AppChallengeSigner challengeSigner,
                            PendingPaymentPolicy pendingPayments) {
        this.routes = Objects.requireNonNull(routes, "routes");
        this.payments = Objects.requireNonNull(payments, "payments");
        this.offerHasher = Objects.requireNonNull(offerHasher, "offerHasher");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.accessVerifier = accessVerifier;
        this.canonical = new CanonicalAppCodec(
                Objects.requireNonNull(challengeSigner, "challengeSigner"));
        this.pendingPayments = Objects.requireNonNull(pendingPayments, "pendingPayments");
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse,
                         FilterChain chain) throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) servletRequest;
        HttpServletResponse response = (HttpServletResponse) servletResponse;
        ProtectedRoute route = routes.find(request).orElse(null);
        if (route == null) {
            chain.doFilter(request, response);
            return;
        }

        try {
            if (canAccess(request, route)) {
                chain.doFilter(request, response);
                return;
            }
            String authorization = request.getHeader(AppHeaders.AUTHORIZATION);
            String mandateHeader = request.getHeader(AppHeaders.MANDATE);
            String offerHeader = request.getHeader(AppHeaders.OFFER);
            boolean currentBinding = authorization != null
                    && authorization.regionMatches(true, 0, "Payment ", 0, 8);
            if (!currentBinding && (mandateHeader == null || offerHeader == null)) {
                paymentRequired(request, response, route);
                return;
            }

            PaymentOffer offer;
            PaymentMandate mandate;
            if (currentBinding) {
                PaymentCredentialEnvelope envelope = canonical.credential(authorization);
                offer = canonical.validateAndReadOffer(envelope, offerHasher);
                mandate = canonical.mandate(envelope, offer, offerHasher);
            } else {
                offer = codec.decode(offerHeader, PaymentOffer.class);
                mandate = codec.decode(mandateHeader, PaymentMandate.class);
            }
            validateRouteBinding(request, route, offer);
            PaymentContext paymentContext = new PaymentContext(offer, route.operation(),
                    null, accessReference(request), true);
            PaymentReceipt receipt;
            try {
                receipt = payments.execute(paymentContext, mandate,
                        route.actualAmount() == null ? null : () -> route.actualAmount().apply(request));
                receipt = reconcilePending(paymentContext, mandate, receipt);
            } catch (IOException e) {
                // Do not expose a container 500 or an upstream response body. No protected
                // resource is released when Facilitator I/O has no authoritative result.
                error(response, HttpServletResponse.SC_BAD_GATEWAY,
                        "APP_FACILITATOR_UNAVAILABLE",
                        "payment facilitator is temporarily unavailable");
                return;
            }
            // Apply the same policy to stored receipts, custom handlers and both header formats.
            receipt = publicReceipt(receipt);
            response.setHeader(AppHeaders.PAYMENT_RECEIPT,
                    canonical.receipt(receipt, offer, mandate.payer()));
            if (!currentBinding) response.setHeader(AppHeaders.RECEIPT, codec.encode(receipt));
            // A submitted transaction is not a completed payment. Keep the protected
            // resource closed until the Facilitator reports a terminal success.
            if (receipt.status() != PaymentReceipt.Status.success) {
                response.setStatus(HttpServletResponse.SC_PAYMENT_REQUIRED);
                write(response, receipt);
                return;
            }
            chain.doFilter(request, response);
        } catch (PaymentException e) {
            String code = AppErrorReason.publicCode(e.code());
            error(response, HttpServletResponse.SC_PAYMENT_REQUIRED, code, AppErrorReason.forCode(code).wireValue());
        } catch (IllegalArgumentException e) {
            error(response, HttpServletResponse.SC_BAD_REQUEST, "APP_INVALID_HEADER", "invalid_params");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "APP_PAYMENT_INTERRUPTED", "payment processing was interrupted");
        }
    }

    private PaymentReceipt reconcilePending(PaymentContext context, PaymentMandate mandate,
                                            PaymentReceipt receipt)
            throws IOException, InterruptedException {
        if (!pendingPayments.enabled() || receipt.status() != PaymentReceipt.Status.pending) {
            return receipt;
        }
        PaymentReceipt current = receipt;
        for (int attempt = 0; attempt < pendingPayments.maxAttempts()
                && current.status() == PaymentReceipt.Status.pending; attempt++) {
            if (attempt > 0 && !pendingPayments.interval().isZero()) {
                long millis = pendingPayments.interval().toMillis();
                int nanos = pendingPayments.interval().getNano() % 1_000_000;
                Thread.sleep(millis, nanos);
            }
            try {
                current = payments.resume(context, mandate);
            } catch (IOException unavailableStatus) {
                // The mutation already has an authoritative pending receipt. If a later read-only
                // status query is temporarily unavailable, retain that receipt (including its
                // transaction reference) instead of replacing it with an ambiguous 502.
                return current;
            }
        }
        return current;
    }

    private boolean canAccess(HttpServletRequest request, ProtectedRoute route) {
        String current = request.getHeader(AppHeaders.APP_ACCESS);
        String legacy = request.getHeader(AppHeaders.ACCESS);
        if (current == null && legacy == null) return false;
        if (accessVerifier == null) throw new PaymentException("APP_ACCESS_DENIED", "access proof is not supported on this route");
        if (current != null) {
            if (accessVerifier.verifyCanonical(current, route, request)) return true;
            throw new PaymentException("APP_ACCESS_DENIED", "access proof is invalid or not entitled");
        }
        AccessProof proof = codec.decode(legacy, AccessProof.class);
        if (accessVerifier.verify(proof, route, request)) return true;
        throw new PaymentException("APP_ACCESS_DENIED", "access proof is invalid or not entitled");
    }

    private void paymentRequired(HttpServletRequest request, HttpServletResponse response,
                                 ProtectedRoute route) throws IOException {
        PaymentOffer offer = route.offer().create(request.getMethod(), absoluteUrl(request),
                route.description());
        PaymentChallenge challenge = canonical.issue(offer, offerHasher);
        response.setStatus(HttpServletResponse.SC_PAYMENT_REQUIRED);
        response.setHeader(AppHeaders.CHALLENGE, canonical.challengeHeader(challenge));
        // Draft compatibility during migration; new integrations must ignore X-APP-*.
        response.setHeader(AppHeaders.OFFER, codec.encode(offer));
        response.setHeader("Cache-Control", "no-store");
        write(response, java.util.Map.of("offerId", offer.offerId(), "challenge", challenge));
    }

    private void validateRouteBinding(HttpServletRequest request, ProtectedRoute route, PaymentOffer offer) {
        if (offer.resource() == null) throw new PaymentException("APP_ROUTE_MISMATCH", "offer resource is required");
        java.net.URI original = java.net.URI.create(offer.resource().url()).normalize();
        java.net.URI actual = java.net.URI.create(absoluteUrl(request)).normalize();
        boolean lifecycle = offer.intent() instanceof com.okx.app.protocol.intent.ChannelIntent
                || offer.intent() instanceof com.okx.app.protocol.intent.SubscriptionIntent;
        if (!lifecycle) {
            if (!request.getMethod().equalsIgnoreCase(offer.resource().method()) || !actual.equals(original)) {
                throw new PaymentException("APP_ROUTE_MISMATCH", "credential does not belong to this HTTP resource");
            }
        } else {
            String sourcePath = original.getPath();
            if (!request.getContextPath().isEmpty() && sourcePath.startsWith(request.getContextPath() + "/")) {
                sourcePath = sourcePath.substring(request.getContextPath().length());
            }
            ProtectedRoute source = routes.find(offer.resource().method(), sourcePath).orElseThrow(() ->
                    new PaymentException("APP_ROUTE_MISMATCH", "original resource is not a protected route"));
            boolean sameScope = route.resourceScope() != null && route.resourceScope().equals(source.resourceScope());
            if ((!sameScope && source.offer() != route.offer()) ||
                    !Objects.equals(original.getScheme(), actual.getScheme()) ||
                    !Objects.equals(original.getRawAuthority(), actual.getRawAuthority())) {
                throw new PaymentException("APP_ROUTE_MISMATCH", "lifecycle route is outside the original resource scope");
            }
        }
        PaymentOffer current = route.offer().create(offer.resource() == null ? route.method()
                        : offer.resource().method(), offer.resource() == null ? route.path()
                        : offer.resource().url(), route.description());
        if (!current.network().equals(offer.network())
                || !current.asset().equalsIgnoreCase(offer.asset())
                || !current.payee().equalsIgnoreCase(offer.payee())
                || !current.intent().equals(offer.intent())
                || current.mode() != offer.mode()
                || !Objects.equals(current.access(), offer.access())
                || !Objects.equals(current.facilitator(), offer.facilitator())
                || !Objects.equals(current.signingHint(), offer.signingHint())) {
            throw new PaymentException("APP_ROUTE_MISMATCH",
                    "echoed offer no longer matches the protected route policy");
        }
        // Force canonicalization here so malformed offers fail before facilitator I/O.
        offerHasher.hash(offer);
    }

    private static String accessReference(HttpServletRequest request) {
        String value = request.getParameter("reference");
        return value == null || value.isBlank() ? null : value;
    }

    private static String absoluteUrl(HttpServletRequest request) {
        StringBuilder url = new StringBuilder(request.getRequestURL());
        if (request.getQueryString() != null) url.append('?').append(request.getQueryString());
        return url.toString();
    }

    private static PaymentReceipt publicReceipt(PaymentReceipt receipt) {
        if (receipt.failure() == null) return receipt;
        String code = AppErrorReason.publicCode(receipt.failure().code());
        var failure = new PaymentReceipt.Failure(code, AppErrorReason.forCode(code).wireValue());
        if (failure.equals(receipt.failure())) return receipt;
        return new PaymentReceipt(receipt.protocol(), receipt.offerId(), receipt.status(), receipt.settledAmount(),
                receipt.onchain(), receipt.accessToken(), failure, receipt.signature(), receipt.issuedAt());
    }

    private static void error(HttpServletResponse response, int status, String code,
                              String message) throws IOException {
        if ("APP_ACCESS_DENIED".equals(code)) status = HttpServletResponse.SC_FORBIDDEN;
        if ("APP_ACCESS_UNAVAILABLE".equals(code)) status = HttpServletResponse.SC_SERVICE_UNAVAILABLE;
        response.setStatus(status);
        AppErrorReason reason = AppErrorReason.forCode(code);
        // Preserve the Java code alongside the protocol reason and retry guidance.
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("code", code);
        body.put("message", message == null ? code : message);
        body.put("reason", reason.wireValue());
        body.put("retriable", reason.retriable());
        write(response, body);
    }

    private static void write(HttpServletResponse response, Object value) throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        JsonSupport.MAPPER.writeValue(response.getOutputStream(), value);
    }
}
