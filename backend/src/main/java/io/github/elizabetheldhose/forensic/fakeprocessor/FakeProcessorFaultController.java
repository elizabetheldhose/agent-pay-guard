package io.github.elizabetheldhose.forensic.fakeprocessor;

import io.github.elizabetheldhose.forensic.fakeprocessor.FakeProcessorStore.FaultMode;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Fault injection for the fake processor: {@code POST /fake-processor/faults {mode, sticky}},
 * {@code DELETE ... /faults} and {@code GET ... /faults}. One-shot unless {@code sticky}; faults apply to charge
 * requests only.
 *
 * <p>DEV AND TEST ONLY. Under the {@code demo} profile (and any other) this controller does not exist, so the demo's
 * processor cannot be told to fail, and {@link FakeProcessorController} ignores a stored fault there as well. Even
 * where it exists, every endpoint answers 404 unless {@link FaultGuard} allows faults (explicit opt-in, no hosted
 * profile).</p>
 */
@RestController
@RequestMapping("/fake-processor/faults")
@Profile({"dev", "test"})
class FakeProcessorFaultController {
    record FaultRequest(String mode, Boolean sticky) {}

    private final FakeProcessorStore store;
    private final FaultGuard faults;

    FakeProcessorFaultController(FakeProcessorStore store, FaultGuard faults) {
        this.store = store;
        this.faults = faults;
    }

    @PostMapping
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

    @DeleteMapping
    ResponseEntity<Map<String, Object>> clearFault() {
        if (!faults.allowed()) {
            return faultsOff();
        }
        store.setFault(FaultMode.NONE, false);
        return currentFault();
    }

    @GetMapping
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

    private static <T> ResponseEntity<T> reply(HttpStatus status, T body) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(body);
    }
}
