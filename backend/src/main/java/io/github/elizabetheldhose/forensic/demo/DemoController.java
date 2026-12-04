package io.github.elizabetheldhose.forensic.demo;

import io.github.elizabetheldhose.forensic.auth.dto.UserDto;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;

/** {@code POST /api/demo/start}: the only way in under the demo profile. Does not exist under any other profile. */
@RestController
@RequestMapping("/api/demo")
@Profile("demo")
public class DemoController {
    private final DemoStartService start;
    private final ClientIpResolver clientIps;
    private final ShopperSessionService sessions;

    public DemoController(DemoStartService start, ClientIpResolver clientIps, ShopperSessionService sessions) {
        this.start = start;
        this.clientIps = clientIps;
        this.sessions = sessions;
    }

    @PostMapping("/start")
    public ResponseEntity<UserDto> start(HttpServletRequest request) {
        DemoStartService.Started started = start.start(clientIps.resolve(request));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, sessions.sessionCookie(started.session().token()).toString())
                .body(started.user());
    }
}
