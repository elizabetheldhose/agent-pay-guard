package io.github.elizabetheldhose.forensic.auth.controller;

import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Sign-out. Phone OTP sign-in is in {@link OtpAuthController}; the demo's sign-in is {@code POST /api/demo/start}. */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final ShopperSessionService sessions;

    public AuthController(ShopperSessionService sessions) {
        this.sessions = sessions;
    }

    /** Ends this device's session only. Always 204, and always clears the cookie. */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        sessions.lookup(request).sessionId().ifPresent(sessions::delete);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, sessions.clearingCookie().toString())
                .build();
    }
}
