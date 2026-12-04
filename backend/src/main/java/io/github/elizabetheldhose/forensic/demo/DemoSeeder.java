package io.github.elizabetheldhose.forensic.demo;

import io.github.elizabetheldhose.forensic.assistant.agent.ManagedAgentService;
import io.github.elizabetheldhose.forensic.assistant.tools.GateClient;
import io.github.elizabetheldhose.forensic.auth.dto.AuthRequests.AddressLabel;
import io.github.elizabetheldhose.forensic.auth.dto.AuthRequests.NewAddress;
import io.github.elizabetheldhose.forensic.auth.service.UserService;
import io.github.elizabetheldhose.forensic.cart.service.CartService;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.ConsentPreview;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.MandateDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.MandateRequest;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateService;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Gives a new demo user everything the scenarios need, through the application's own services only: no SQL on
 * payment, task or ledger state.
 *
 * <ol>
 *   <li>a delivery address, so checkout works;</li>
 *   <li>the assistant turned on (the user's managed agent);</li>
 *   <li>a past order, so "restock my usual groceries" has something to restock. It is paid through the real gate by
 *       the assistant's own agent under a short-lived mandate of its own, then that mandate is revoked. The order
 *       therefore counts as history, and its spending counts against the throwaway mandate, never the demo
 *       mandate's weekly limit;</li>
 *   <li>the demo mandate the user "approved": weekly ₹3,000, per order ₹1,000, ask above ₹500, a few categories,
 *       trusted seller Limely Fresh, new sellers need approval.</li>
 * </ol>
 */
@Component
@Profile("demo")
public class DemoSeeder {
    public static final long WEEKLY_PAISE = 300_000;
    public static final long PER_ORDER_PAISE = 100_000;
    public static final long ASK_ABOVE_PAISE = 50_000;
    public static final String TRUSTED_SELLER = "Limely Fresh";
    /** The categories of the demo mandate; the last one holds the demo-only listings. */
    public static final List<String> CATEGORIES =
            List.of("fruits", "vegetables", "dairy-eggs", "bakery", "staples", "assistant-demo");
    /** The past order: slug to quantity. */
    public static final Map<String, Integer> PAST_ORDER = orderedMap();

    private static final List<String> HISTORY_CATEGORIES = List.of("fruits", "vegetables", "dairy-eggs");

    private final ManagedAgentService managedAgents;
    private final MandateService mandates;
    private final CartService carts;
    private final GateClient gate;
    private final UserService users;
    private final DemoUserRepository repository;
    private final DemoProperties properties;

    public DemoSeeder(ManagedAgentService managedAgents, MandateService mandates, CartService carts, GateClient gate,
                      UserService users, DemoUserRepository repository, DemoProperties properties) {
        this.managedAgents = managedAgents;
        this.mandates = mandates;
        this.carts = carts;
        this.gate = gate;
        this.users = users;
        this.repository = repository;
        this.properties = properties;
    }

    private static Map<String, Integer> orderedMap() {
        Map<String, Integer> order = new LinkedHashMap<>();
        order.put("robusta-banana", 1);
        order.put("tomato-local", 1);
        order.put("whole-milk", 1);
        return java.util.Collections.unmodifiableMap(order);
    }

    /** @throws RuntimeException when anything fails; the caller then deletes the half-made user */
    public void seed(long userId) {
        users.addAddress(userId, new NewAddress(AddressLabel.HOME, "12, 4th Cross, Indiranagar", "Bengaluru", "560038"));
        Agent agent = managedAgents.enable(userId);
        long seller = repository.sellerId(TRUSTED_SELLER);

        MandateDto history = approve(userId, agent.agentId(), 100_000, 100_000, 100_000, HISTORY_CATEGORIES, seller);
        PAST_ORDER.forEach((slug, quantity) -> carts.addItemForUser(userId, slug, quantity));
        GateClient.Snapshot snapshot = gate.snapshot(agent.agentId(), PAST_ORDER);
        GateClient.Decision decision = gate.submit(
                gate.sign(agent.agentId(), history.id(), snapshot, "demo-history-" + UUID.randomUUID()));
        if (!"APPROVED".equals(decision.state())) {
            throw new IllegalStateException("The demo's past order was not approved: " + decision.state());
        }
        awaitPaid(decision.attemptId());
        mandates.revoke(userId, history.id());

        approve(userId, agent.agentId(), WEEKLY_PAISE, PER_ORDER_PAISE, ASK_ABOVE_PAISE, CATEGORIES, seller);
    }

    private MandateDto approve(long userId, UUID agentId, long weekly, long perOrder, long askAbove,
                               List<String> categories, long seller) {
        MandateRequest request = new MandateRequest(agentId, weekly, perOrder, askAbove, categories, List.of(seller),
                true, 7, null);
        ConsentPreview preview = mandates.preview(userId, request);
        return mandates.create(userId, new MandateRequest(agentId, weekly, perOrder, askAbove, categories,
                List.of(seller), true, 7, preview.consentHash()));
    }

    private void awaitPaid(UUID attemptId) {
        long deadline = System.nanoTime() + properties.seedTimeout().toNanos();
        while (System.nanoTime() < deadline) {
            String state = repository.executionState(attemptId);
            if ("SUCCEEDED".equals(state)) {
                return;
            }
            if ("FAILED".equals(state) || "MANUAL_REVIEW".equals(state)) {
                throw new IllegalStateException("The demo's past order ended as " + state);
            }
            try {
                Thread.sleep(Duration.ofMillis(100));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while seeding the demo", interrupted);
            }
        }
        throw new IllegalStateException("The demo's past order was not paid in time");
    }
}
