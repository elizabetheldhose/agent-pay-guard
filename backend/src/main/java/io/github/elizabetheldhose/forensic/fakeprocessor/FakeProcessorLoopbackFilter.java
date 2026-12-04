package io.github.elizabetheldhose.forensic.fakeprocessor;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.InetAddress;

/**
 * The fake processor answers only to this machine: the payment executor reaches it over HTTP on
 * {@code localhost}, and nobody else has a reason to. A request from any other address gets a plain 404, as if the
 * route did not exist. The TCP peer address is used; forwarded headers are never consulted, so they cannot be forged
 * into a loopback address.
 */
@Component
@Profile({"dev", "test", "demo"})
@Order(Ordered.HIGHEST_PRECEDENCE)
class FakeProcessorLoopbackFilter extends OncePerRequestFilter {
    static final String PREFIX = "/fake-processor";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !(path.equals(PREFIX) || path.startsWith(PREFIX + "/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isLoopback(request.getRemoteAddr())) {
            chain.doFilter(request, response);
            return;
        }
        response.sendError(HttpServletResponse.SC_NOT_FOUND);
    }

    static boolean isLoopback(String address) {
        try {
            return address != null && InetAddress.getByName(address).isLoopbackAddress();
        } catch (IOException notAnAddress) {
            return false;
        }
    }
}
