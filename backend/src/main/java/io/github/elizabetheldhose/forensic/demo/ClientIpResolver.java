package io.github.elizabetheldhose.forensic.demo;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/**
 * The client IP for the demo's per-IP limit. The TCP peer is the platform's proxy, so behind Vercel and Render it is
 * the same for everyone. The Next.js proxy therefore sends {@code X-Demo-Client-Ip} together with
 * {@code X-Proxy-Secret}; the header is believed only when the secret matches {@code limely.demo.proxy-secret}.
 * With no secret configured, or a wrong or missing one, the header is ignored and the TCP peer is used.
 */
@Component
public class ClientIpResolver {
    public static final String SECRET_HEADER = "X-Proxy-Secret";
    public static final String IP_HEADER = "X-Demo-Client-Ip";
    private static final Pattern IP_LITERAL = Pattern.compile("^[0-9a-fA-F:.]{2,45}$");

    private final byte[] secret;

    public ClientIpResolver(DemoProperties properties) {
        this.secret = properties.proxySecret().strip().getBytes(StandardCharsets.UTF_8);
    }

    public String resolve(HttpServletRequest request) {
        String presented = request.getHeader(SECRET_HEADER);
        String forwarded = request.getHeader(IP_HEADER);
        if (secret.length > 0 && presented != null && forwarded != null
                && MessageDigest.isEqual(secret, presented.getBytes(StandardCharsets.UTF_8))) {
            String ip = forwarded.strip();
            if (IP_LITERAL.matcher(ip).matches() && isIpLiteral(ip)) {
                return ip;
            }
        }
        return request.getRemoteAddr();
    }

    private static boolean isIpLiteral(String text) {
        try {
            // Only digits, hex letters, ':' and '.' get here, so this never triggers a DNS lookup.
            InetAddress.getByName(text);
            return true;
        } catch (Exception notAnIp) {
            return false;
        }
    }
}
