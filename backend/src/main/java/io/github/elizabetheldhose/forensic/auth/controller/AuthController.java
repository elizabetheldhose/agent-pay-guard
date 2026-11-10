package io.github.elizabetheldhose.forensic.auth.controller;

import io.github.elizabetheldhose.forensic.auth.dto.AuthRequests.OtpRequest;
import io.github.elizabetheldhose.forensic.auth.dto.AuthRequests.OtpVerify;
import io.github.elizabetheldhose.forensic.auth.dto.SignInResponse;
import io.github.elizabetheldhose.forensic.auth.dto.SignInResponse.CartMergeDto;
import io.github.elizabetheldhose.forensic.auth.otp.OtpService;
import io.github.elizabetheldhose.forensic.auth.service.SignInService;
import io.github.elizabetheldhose.forensic.auth.service.SignInService.SignIn;
import io.github.elizabetheldhose.forensic.auth.service.UserService;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService.Lookup;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Phone OTP sign-in.
 *
 * <p>The per-IP limit uses {@link HttpServletRequest#getRemoteAddr()} only, the TCP peer.
 * {@code X-Forwarded-For} is not trusted: the Next.js rewrite proxy passes a client-supplied
 * value through untouched and adds none of its own, so any forwarded header could be forged.</p>
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final OtpService otp;
    private final SignInService signIn;
    private final UserService users;
    private final ShopperSessionService sessions;

    public AuthController(OtpService otp, SignInService signIn, UserService users, ShopperSessionService sessions) {
        this.otp = otp;
        this.signIn = signIn;
        this.users = users;
        this.sessions = sessions;
    }

    /** Same 202 whether or not the phone has an account. */
    @PostMapping("/otp/request")
    public ResponseEntity<Map<String, Long>> requestCode(@Valid @RequestBody OtpRequest body,
                                                        HttpServletRequest request) {
        long retryAfter = otp.request(body.phone(), request.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore())
                .body(Map.of("retryAfterSeconds", retryAfter));
    }

    @PostMapping("/otp/verify")
    public ResponseEntity<SignInResponse> verify(@Valid @RequestBody OtpVerify body, HttpServletRequest request) {
        otp.verify(body.phone(), body.code());
        Lookup current = sessions.lookup(request);
        SignIn result = signIn.signIn(body.phone(), current);
        SignInResponse response = new SignInResponse(users.get(result.userId()), result.newUser(),
                new CartMergeDto(result.merge().merged(), result.merge().linesAdded(), result.merge().linesCapped()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, sessions.sessionCookie(result.session().token()).toString())
                .body(response);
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
