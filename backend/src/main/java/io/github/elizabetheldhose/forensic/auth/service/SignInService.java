package io.github.elizabetheldhose.forensic.auth.service;

import io.github.elizabetheldhose.forensic.auth.user.UserRepository;
import io.github.elizabetheldhose.forensic.cart.service.CartMergeService;
import io.github.elizabetheldhose.forensic.cart.service.CartMergeService.MergeResult;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService.Lookup;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService.NewSession;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Optional;

/**
 * The database half of a successful OTP verification, in one transaction:
 * find-or-create the user, merge the guest cart, and rotate the session.
 *
 * <p><strong>Lock order</strong> (extends the cart order in {@code CartRepository}):
 * current session row → {@code app_user} row → user cart → guest cart → cart items.</p>
 *
 * <p><strong>Session rotation.</strong> A brand-new token is issued and the request's session row
 * is deleted, so a session id planted before sign-in (session fixation) is useless afterwards.
 * The user's sessions on other devices are separate rows and stay valid.</p>
 */
@Service
public class SignInService {
    private final UserRepository users;
    private final ShopperSessionService sessions;
    private final CartMergeService cartMerge;
    private final Clock clock;

    public SignInService(UserRepository users, ShopperSessionService sessions, CartMergeService cartMerge,
                         Clock clock) {
        this.users = users;
        this.sessions = sessions;
        this.cartMerge = cartMerge;
        this.clock = clock;
    }

    public record SignIn(long userId, boolean newUser, MergeResult merge, NewSession session) {}

    @Transactional
    public SignIn signIn(String phone, Lookup current) {
        Optional<Long> previousSession = current.sessionId().filter(sessions::lock);

        Optional<Long> inserted = users.insertIfAbsent(phone, clock.instant());
        long userId = users.lockByPhone(phone);

        // Only a guest session has a guest cart; a session already signed in (as anyone) does not.
        MergeResult merge = previousSession.isPresent() && current.userId().isEmpty()
                ? cartMerge.mergeGuestCart(previousSession.get(), userId)
                : new MergeResult(false, 0, 0);

        NewSession session = sessions.createForUser(userId);
        previousSession.ifPresent(sessions::delete);
        return new SignIn(userId, inserted.isPresent(), merge, session);
    }
}
