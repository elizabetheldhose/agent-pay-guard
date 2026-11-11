package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.trust.payment.PaymentClaimService.Action;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentClaimService.Job;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentResolution.Kind;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentResolution.Via;
import io.github.elizabetheldhose.forensic.trust.payment.ProcessorClient.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;

/**
 * Pays APPROVED attempts exactly once. A poll runs three steps per payment:
 * <ol>
 *   <li><b>Claim</b> ({@link PaymentClaimService}): lock a due outbox row with SKIP LOCKED, lease it,
 *       mark it EXECUTING, COMMIT.</li>
 *   <li><b>Call the processor</b> over HTTP with the payment's processor key, with no database
 *       transaction open. A timeout, 5xx or connection error is UNKNOWN, never FAILED.</li>
 *   <li><b>Save the result</b> ({@link PaymentResultService}) in a new short transaction.</li>
 * </ol>
 * A payment that is UNKNOWN (or whose executor died, i.e. its lease ran out) is resolved by asking
 * the processor about its key. SUCCEEDED and DECLINED are final; NOT_FOUND means the charge never
 * happened, so it is re-sent with the SAME key, which the processor can never charge twice.
 */
@Slf4j
@Component
public class PaymentExecutor {
    private final PaymentClaimService claims;
    private final PaymentResultService results;
    private final ProcessorClient processor;
    private final ProcessorCircuitBreaker breaker;
    private final PaymentCrashHook crashHook;
    private final PaymentProperties properties;

    public PaymentExecutor(PaymentClaimService claims, PaymentResultService results, ProcessorClient processor,
                           ProcessorCircuitBreaker breaker, PaymentCrashHook crashHook,
                           PaymentProperties properties) {
        this.claims = claims;
        this.results = results;
        this.processor = processor;
        this.breaker = breaker;
        this.crashHook = crashHook;
        this.properties = properties;
    }

    @Scheduled(initialDelayString = "${limely.payments.executor.poll-interval:500ms}",
            fixedDelayString = "${limely.payments.executor.poll-interval:500ms}")
    public void run() {
        try {
            pollOnce();
        } catch (RuntimeException failure) {
            // One failed poll must never stop the next one; claimed rows are recovered by their lease.
            log.warn("Payment executor poll failed: {}", failure.getClass().getSimpleName(), failure);
        }
    }

    /**
     * Claims up to {@code batchSize} due payments and runs them in parallel, returning when all are
     * done. Several instances (or threads) may poll at once: a row is claimed by exactly one.
     *
     * @return how many payments this poll processed
     */
    public int pollOnce() {
        List<Job> jobs = new ArrayList<>();
        while (jobs.size() < properties.executor().batchSize()) {
            Optional<Job> job = claims.claimNext(!breaker.chargesAllowed());
            if (job.isEmpty()) {
                break;
            }
            jobs.add(job.get());
        }
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            jobs.forEach(job -> workers.submit(() -> process(job)));
        }
        return jobs.size();
    }

    private void process(Job job) {
        try {
            PaymentResolution resolution = callProcessor(job);
            // Test seam: the executor "dies" here, after the processor answered, before the result is saved.
            crashHook.afterProcessorCall(job.attemptId(), resolution);
            if (!results.apply(job, resolution)) {
                log.info("Dropped a stale result for payment {}: another executor owns it now", job.attemptId());
            }
        } catch (RuntimeException failure) {
            // Exactly what a dead process leaves behind: the row stays leased and is recovered as
            // UNKNOWN when the lease expires. The charge (if any) is found again by its key.
            log.warn("Payment {} was not saved ({}); it will be recovered when its lease expires",
                    job.attemptId(), failure.getClass().getSimpleName());
        }
    }

    private PaymentResolution callProcessor(Job job) {
        if (job.action() == Action.CHARGE) {
            return resolve(charge(job), Via.CHARGE);
        }
        Result status = observe(processor.query(job.processorKey()));
        if (status.kind() != ProcessorClient.Kind.NOT_FOUND) {
            return resolve(status, Via.QUERY);
        }
        // The processor has never seen this key: the charge did not happen. Send it again with the
        // SAME key (a new charge is not possible: the processor dedupes by key).
        if (!breaker.chargesAllowed()) {
            return new PaymentResolution(Kind.DEFERRED, Via.RESEND, "circuit breaker open");
        }
        return resolve(charge(job), Via.RESEND);
    }

    private Result charge(Job job) {
        return observe(processor.charge(job.processorKey(), job.amountPaise(), "INR"));
    }

    private Result observe(Result result) {
        breaker.record(result.kind() == ProcessorClient.Kind.TRANSIENT);
        return result;
    }

    private static PaymentResolution resolve(Result result, Via via) {
        return switch (result.kind()) {
            case SUCCEEDED -> new PaymentResolution(Kind.SUCCEEDED, via, null);
            case DECLINED -> new PaymentResolution(Kind.DECLINED, via, null);
            case TRANSIENT -> new PaymentResolution(Kind.UNRESOLVED, via, result.detail());
            case NOT_FOUND -> new PaymentResolution(Kind.UNRESOLVED, via, "unexpected NOT_FOUND after a charge");
        };
    }
}
