package io.github.elizabetheldhose.forensic.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * CSRF defence for the cookie-authenticated shop API: a state-changing request
 * (POST/PATCH/PUT/DELETE) under {@code /api/**} must carry an {@code Origin} header from
 * {@code limely.security.allowed-origins}; otherwise it is rejected with 403 before any handler
 * runs. A missing Origin is rejected too: browsers always send it on these methods.
 *
 * <p>The investigator's {@code /api/v1/**} is exempt. It is not cookie-authenticated and is also
 * called by non-browser clients that send no Origin.</p>
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class OriginCheckFilter extends OncePerRequestFilter {
    private static final Set<String> STATE_CHANGING = Set.of("POST", "PATCH", "PUT", "DELETE");
    /**
     * Agent endpoints: authenticated only by an Ed25519 request signature, never by the session
     * cookie, so a cross-site request gains nothing and CSRF does not apply. Exact paths only:
     * the cookie-authenticated {@code /api/trust/attempts/{id}/approve} stays protected.
     */
    private static final Set<String> SIGNATURE_AUTHENTICATED = Set.of("/api/trust/attempts", "/api/trust/cart-snapshots");
    private static final String BODY = """
            {"type":"about:blank","title":"Forbidden","status":403,\
            "detail":"This request did not come from an allowed origin."}""";

    private final Set<String> allowedOrigins;

    public OriginCheckFilter(@Value("${limely.security.allowed-origins}") String[] allowedOrigins) {
        this.allowedOrigins = Arrays.stream(allowedOrigins).map(String::trim).filter(origin -> !origin.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        if (this.allowedOrigins.isEmpty()) {
            throw new IllegalStateException("limely.security.allowed-origins must list at least one origin");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !STATE_CHANGING.contains(request.getMethod())
                || !path.startsWith("/api/")
                || path.startsWith("/api/v1/")
                || ("POST".equals(request.getMethod()) && SIGNATURE_AUTHENTICATED.contains(path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String origin = request.getHeader("Origin");
        if (origin != null && allowedOrigins.contains(origin)) {
            chain.doFilter(request, response);
            return;
        }
        log.info("Rejected {} {}: origin {}", request.getMethod(), request.getRequestURI(),
                origin == null ? "missing" : "not allowed");
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write(BODY);
    }
}
