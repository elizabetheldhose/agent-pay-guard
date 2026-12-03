package io.github.elizabetheldhose.forensic.fakeprocessor;

import io.github.elizabetheldhose.forensic.fakeprocessor.FakeProcessorStore.Charge;
import io.github.elizabetheldhose.forensic.fakeprocessor.FakeProcessorStore.FaultMode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A fake payment processor that behaves like an external system and fails on command.
 * DEV AND TEST ONLY ({@link FakeProcessorConfig}); the application reaches it over HTTP only.
 *
 * <ul>
 *   <li>{@code POST /fake-processor/charges {key, amountPaise, currency}}: 200 SUCCEEDED or 402
 *       DECLINED. The key is UNIQUE: a repeated key returns the stored result and never charges twice.</li>
 *   <li>{@code GET /fake-processor/charges/{key}}: 200 with the stored result, or 404 NOT_FOUND.</li>
 *   <li>{@code POST /fake-processor/faults {mode, sticky}}, {@code DELETE ... /faults}, {@code GET ... /faults}:
 *       fault injection, one-shot unless {@code sticky}. Faults apply to charge requests only.</li>
 * </ul>
 */
@RestController
@RequestMapping("/fake-processor")
@Profile({"dev", "test"})
class FakeProcessorController {
    record ChargeRequest(String key, Long amountPaise, String currency) {}

    record FaultRequest(String mode, Boolean sticky) {}

    private final FakeProcessorStore store;
    private final FaultGuard faults;
    private final Duration stall;
    private final Duration slow;

    FakeProcessorController(FakeProcessorStore store, FaultGuard faults,
                            @Value("${limely.fake-processor.stall:PT7S}") Duration stall,
                            @Value("${limely.fake-processor.slow:PT2S}") Duration slow) {
        this.store = store;
        this.faults = faults;
        this.stall = stall;
        this.slow = slow;
    }

    @PostMapping("/charges")
    ResponseEntity<Map<String, Object>> charge(@RequestBody ChargeRequest request) {
        UUID key = parseKey(request.key());
        if (key == null || request.amountPaise() == null || request.amountPaise() < 1
                || request.currency() == null || !request.currency().matches("[A-Z]{3}")) {
            return reply(HttpStatus.BAD_REQUEST,
                    Map.of("error", "key (uuid), amountPaise (>0) and currency are required"));
        }
        // Hosted payments always succeed: a stored fault is ignored (and left alone) unless faults are allowed.
        FaultMode fault = faults.allowed() ? store.takeFault() : FaultMode.NONE;
        switch (fault) {
            case ERROR_500_NO_CHARGE -> {
                return reply(HttpStatus.INTERNAL_SERVER_ERROR, Map.of("error", "processor error"));
            }
            case TIMEOUT_NO_CHARGE -> {
                sleep(stall);
                return reply(HttpStatus.GATEWAY_TIMEOUT, Map.of("error", "timeout"));
            }
            case SLOW -> sleep(slow);
            default -> { }
        }
        Charge stored = store.charge(key, request.amountPaise(), request.currency(), fault == FaultMode.DECLINE);
        if (stored.amountPaise() != request.amountPaise() || !stored.currency().equals(request.currency())) {
            return reply(HttpStatus.CONFLICT, Map.of("error", "this key was used for a different charge"));
        }
        if (fault == FaultMode.CHARGE_THEN_TIMEOUT) {
            sleep(stall); // the charge is stored; the caller has given up by now
        }
        if (fault == FaultMode.ERROR_500_AFTER_CHARGE) {
            return reply(HttpStatus.INTERNAL_SERVER_ERROR, Map.of("error", "processor error"));
        }
        return reply("DECLINED".equals(stored.status()) ? HttpStatus.PAYMENT_REQUIRED : HttpStatus.OK, view(stored));
    }

    @GetMapping("/charges/{key}")
    ResponseEntity<Map<String, Object>> find(@PathVariable String key) {
        UUID parsed = parseKey(key);
        if (parsed == null) {
            return reply(HttpStatus.BAD_REQUEST, Map.of("error", "key must be a uuid"));
        }
        return store.find(parsed).map(c -> reply(HttpStatus.OK, view(c)))
                .orElseGet(() -> reply(HttpStatus.NOT_FOUND, Map.of("key", parsed.toString(), "status", "NOT_FOUND")));
    }

    @GetMapping("/charges")
    ResponseEntity<List<Map<String, Object>>> all() {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(store.all().stream().map(FakeProcessorController::view).toList());
    }

    @PostMapping("/faults")
    ResponseEntity<Map<String, Object>> setFault(@RequestBody FaultRequest request) {
        if (!faults.allowed()) {
            return faultsOff();
        }
        FaultMode mode;
        try {
            mode = FaultMode.valueOf(request.mode() == null ? "" : request.mode().toUpperCase());
        } catch (IllegalArgumentException unknown) {
            return reply(HttpStatus.BAD_REQUEST,
                    Map.of("error", "mode must be one of " + List.of(FaultMode.values())));
        }
        store.setFault(mode, Boolean.TRUE.equals(request.sticky()));
        return currentFault();
    }

    @DeleteMapping("/faults")
    ResponseEntity<Map<String, Object>> clearFault() {
        if (!faults.allowed()) {
            return faultsOff();
        }
        store.setFault(FaultMode.NONE, false);
        return currentFault();
    }

    @GetMapping("/faults")
    ResponseEntity<Map<String, Object>> currentFault() {
        if (!faults.allowed()) {
            return faultsOff();
        }
        FakeProcessorStore.Fault fault = store.fault();
        return reply(HttpStatus.OK, Map.of("mode", fault.mode().name(), "sticky", fault.sticky()));
    }

    private static ResponseEntity<Map<String, Object>> faultsOff() {
        return reply(HttpStatus.NOT_FOUND, Map.of("error", "fault injection is not available here"));
    }

    private static Map<String, Object> view(Charge charge) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", charge.key().toString());
        out.put("status", charge.status());
        out.put("amountPaise", charge.amountPaise());
        out.put("currency", charge.currency());
        out.put("requestCount", charge.requestCount());
        return out;
    }

    private static <T> ResponseEntity<T> reply(HttpStatus status, T body) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(body);
    }

    private static UUID parseKey(String text) {
        try {
            return text == null ? null : UUID.fromString(text);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
