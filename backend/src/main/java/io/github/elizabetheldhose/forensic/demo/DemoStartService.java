package io.github.elizabetheldhose.forensic.demo;

import io.github.elizabetheldhose.forensic.auth.dto.UserDto;
import io.github.elizabetheldhose.forensic.auth.service.UserService;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService.NewSession;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

/** "Try the demo": caps, then a fresh seeded demo user and a normal session for it. */
@Slf4j
@Service
@Profile("demo")
public class DemoStartService {
    static final ZoneId BUDGET_ZONE = ZoneId.of("Asia/Kolkata");
    static final String DISPLAY_NAME = "Demo shopper";

    public record Started(UserDto user, NewSession session) {}

    private final DemoRateLimiter limiter;
    private final DemoUserRepository users;
    private final DemoSeeder seeder;
    private final DemoCleanupService cleanup;
    private final UserService userService;
    private final ShopperSessionService sessions;
    private final DemoProperties properties;
    private final Clock clock;

    public DemoStartService(DemoRateLimiter limiter, DemoUserRepository users, DemoSeeder seeder,
                            DemoCleanupService cleanup, UserService userService, ShopperSessionService sessions,
                            DemoProperties properties, Clock clock) {
        this.limiter = limiter;
        this.users = users;
        this.seeder = seeder;
        this.cleanup = cleanup;
        this.userService = userService;
        this.sessions = sessions;
        this.properties = properties;
        this.clock = clock;
    }

    public Started start(String clientIp) {
        limiter.check(clientIp);
        Instant now = clock.instant();
        Instant dayStart = now.atZone(BUDGET_ZONE).toLocalDate().atStartOfDay(BUDGET_ZONE).toInstant();
        if (users.countCreatedSince(dayStart) >= properties.globalDaily()) {
            throw DemoProblems.unavailable("demo_daily_cap",
                    "Today's demo accounts are all taken. Please come back tomorrow.");
        }
        long userId = users.insert(DISPLAY_NAME, now);
        try {
            seeder.seed(userId);
            NewSession session = sessions.createForUser(userId);
            return new Started(userService.get(userId), session);
        } catch (RuntimeException failure) {
            log.warn("Could not set up a demo user: {}", failure.getClass().getSimpleName(), failure);
            try {
                cleanup.deleteDemoUser(userId);
            } catch (RuntimeException ignored) {
                // The hourly cleanup removes it once it is a day old.
            }
            throw DemoProblems.unavailable("demo_setup_failed", "The demo could not be set up. Please try again.");
        }
    }
}
