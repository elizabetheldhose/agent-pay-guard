package io.github.elizabetheldhose.forensic.demo;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/** Tells the frontend whether this server is the hosted demo. Exists in every profile. */
@RestController
@RequestMapping("/api/demo")
public class DemoInfoController {
    /** @param videoUrl the demo video link, or null when none is configured (the UI then hides the link) */
    public record DemoConfigDto(boolean demo, String videoUrl) {}

    private final DemoProperties properties;

    public DemoInfoController(DemoProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/config")
    public ResponseEntity<DemoConfigDto> config() {
        String video = properties.enabled() && !properties.videoUrl().isBlank() ? properties.videoUrl().strip() : null;
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(1)).cachePublic())
                .body(new DemoConfigDto(properties.enabled(), video));
    }
}
