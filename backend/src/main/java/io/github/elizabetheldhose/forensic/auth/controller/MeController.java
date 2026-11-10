package io.github.elizabetheldhose.forensic.auth.controller;

import io.github.elizabetheldhose.forensic.auth.dto.AddressDto;
import io.github.elizabetheldhose.forensic.auth.dto.AuthRequests.NewAddress;
import io.github.elizabetheldhose.forensic.auth.dto.AuthRequests.ProfileUpdate;
import io.github.elizabetheldhose.forensic.auth.dto.UserDto;
import io.github.elizabetheldhose.forensic.auth.service.NotSignedInException;
import io.github.elizabetheldhose.forensic.auth.service.UserService;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService.Lookup;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in shopper's profile. Every endpoint answers 401 for guests. */
@RestController
@RequestMapping("/api/me")
public class MeController {
    private final UserService users;
    private final ShopperSessionService sessions;

    public MeController(UserService users, ShopperSessionService sessions) {
        this.users = users;
        this.sessions = sessions;
    }

    @GetMapping
    public ResponseEntity<UserDto> me(HttpServletRequest request) {
        return ok(users.get(userId(request)));
    }

    @PatchMapping
    public ResponseEntity<UserDto> update(@Valid @RequestBody ProfileUpdate body, HttpServletRequest request) {
        return ok(users.updateProfile(userId(request), body));
    }

    @PostMapping("/addresses")
    public ResponseEntity<AddressDto> addAddress(@Valid @RequestBody NewAddress body, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(users.addAddress(userId(request), body));
    }

    private long userId(HttpServletRequest request) {
        Lookup lookup = sessions.lookup(request);
        return lookup.userId().orElseThrow(NotSignedInException::new);
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
