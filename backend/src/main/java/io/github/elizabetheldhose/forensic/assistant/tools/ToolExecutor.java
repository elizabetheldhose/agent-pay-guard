package io.github.elizabetheldhose.forensic.assistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.assistant.Plural;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolCall;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolDefinition;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantLedger;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.AdditionRow;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.TaskRow;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.UsualItem;
import io.github.elizabetheldhose.forensic.assistant.task.LimitReachedException;
import io.github.elizabetheldhose.forensic.assistant.task.LlmLimits;
import io.github.elizabetheldhose.forensic.assistant.task.TaskEventService;
import io.github.elizabetheldhose.forensic.assistant.task.TaskLifecycle;
import io.github.elizabetheldhose.forensic.assistant.task.TaskScope;
import io.github.elizabetheldhose.forensic.assistant.task.TaskScope.RequestedItem;
import io.github.elizabetheldhose.forensic.assistant.tools.AssistantCatalog.ProductView;
import io.github.elizabetheldhose.forensic.assistant.tools.GateClient.Decision;
import io.github.elizabetheldhose.forensic.assistant.tools.GateClient.GateException;
import io.github.elizabetheldhose.forensic.assistant.tools.GateClient.Snapshot;
import io.github.elizabetheldhose.forensic.cart.dto.CartDto;
import io.github.elizabetheldhose.forensic.cart.dto.CartLineDto;
import io.github.elizabetheldhose.forensic.cart.exception.CartItemNotFoundException;
import io.github.elizabetheldhose.forensic.cart.exception.InvalidCartRequestException;
import io.github.elizabetheldhose.forensic.cart.exception.OutOfStockException;
import io.github.elizabetheldhose.forensic.cart.service.CartService;
import io.github.elizabetheldhose.forensic.catalog.exception.ProductNotFoundException;
import io.github.elizabetheldhose.forensic.trust.crypto.Rupees;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The tool layer: plain code that enforces the task's scope. The model only asks; every check
 * here is made against the stored task and the database, never against anything the model says.
 * All data access is keyed by {@code ctx.userId}, so no tool can reach another user.
 */
@Component
public class ToolExecutor {
    /** What a tool call did. endsLoop: the task has left RUNNING (or ended), so the model is not called again. */
    public record Outcome(String content, boolean endsLoop) {
        static Outcome keepGoing(String content) {
            return new Outcome(content, false);
        }

        static Outcome stop(String content) {
            return new Outcome(content, true);
        }
    }

    private static final int GATE_TRIES = 3;
    /** The error code of a payment request when the task has added nothing that is still in the cart. */
    public static final String NOTHING_TO_PAY = "nothing_to_pay";

    private final ToolSchemas schemas;
    private final AssistantRepository repository;
    private final AssistantCatalog catalog;
    private final CartService carts;
    private final GateClient gate;
    private final TaskEventService events;
    private final TaskLifecycle lifecycle;
    private final AssistantLedger ledger;
    private final LlmLimits limits;
    private final ObjectMapper json;
    private final Clock clock;

    public ToolExecutor(ToolSchemas schemas, AssistantRepository repository, AssistantCatalog catalog,
                        CartService carts, GateClient gate, TaskEventService events, TaskLifecycle lifecycle,
                        AssistantLedger ledger, LlmLimits limits, ObjectMapper json, Clock clock) {
        this.limits = limits;
        this.schemas = schemas;
        this.repository = repository;
        this.catalog = catalog;
        this.carts = carts;
        this.gate = gate;
        this.events = events;
        this.lifecycle = lifecycle;
        this.ledger = ledger;
        this.json = json;
        this.clock = clock;
    }

    public Outcome execute(TaskContext ctx, ToolCall call) {
        Optional<ToolDefinition> tool = schemas.find(call.name());
        if (tool.isEmpty()) {
            return reject(ctx, call.name(), "unknown_tool", null, null,
                    "The assistant tried to use a tool it does not have (" + safeName(call.name()) + ").");
        }
        Optional<String> problem = ToolSchemas.validate(tool.get().inputSchema(), call.arguments());
        if (problem.isPresent()) {
            return reject(ctx, call.name(), "invalid_arguments", null, null,
                    "The assistant sent " + call.name() + " arguments that do not match its schema. " + problem.get());
        }
        JsonNode args = call.arguments();
        return switch (call.name()) {
            case ToolSchemas.GET_USUAL_ITEMS -> getUsualItems(ctx);
            case ToolSchemas.SEARCH_PRODUCTS -> searchProducts(ctx, args.get("query").asText(),
                    args.hasNonNull("category") ? args.get("category").asText() : null);
            case ToolSchemas.GET_PRODUCT -> getProduct(ctx, args.get("slug").asText());
            case ToolSchemas.GET_CART -> getCart(ctx);
            case ToolSchemas.ADD_TO_CART -> addToCart(ctx, args.get("slug").asText(), args.get("qty").asInt());
            case ToolSchemas.SET_QUANTITY -> setQuantity(ctx, args.get("slug").asText(), args.get("qty").asInt());
            case ToolSchemas.REMOVE_FROM_CART -> removeFromCart(ctx, args.get("slug").asText());
            case ToolSchemas.REQUEST_PAYMENT -> modelRequestsPayment(ctx);
            case ToolSchemas.FINISH -> finish(ctx, args.get("summary").asText());
            default -> reject(ctx, call.name(), "unknown_tool", null, null, "Unknown tool.");
        };
    }

    // ---- Read-only tools -------------------------------------------------------------------

    private Outcome getUsualItems(TaskContext ctx) {
        List<UsualItem> usual = repository.usualItems(ctx.userId);
        ArrayNode items = json.createArrayNode();
        int outOfScope = 0;
        for (UsualItem item : usual) {
            if (!ctx.scope.allowedCategories().contains(item.categorySlug())) {
                outOfScope++;
                continue;
            }
            items.addObject().put("slug", item.slug()).put("name", CatalogText.wrap(item.name()))
                    .put("category", item.categorySlug()).put("usual_quantity", item.usualQuantity());
        }
        ObjectNode result = json.createObjectNode().put("ok", true);
        result.put("orders_considered", repository.succeededOrderCount(ctx.userId));
        result.set("items", items);
        if (outOfScope > 0) {
            result.put("note", outOfScope + " usual item(s) are outside the categories allowed for this task.");
        }
        step(ctx, ToolSchemas.GET_USUAL_ITEMS, "ok", "INFO", "Read your past orders",
                "Found " + Plural.count(items.size(), "item") + " you buy regularly.");
        return Outcome.keepGoing(result.toString());
    }

    private Outcome searchProducts(TaskContext ctx, String query, String category) {
        if (category != null && !ctx.scope.allowedCategories().contains(category)) {
            return reject(ctx, ToolSchemas.SEARCH_PRODUCTS, "category_not_allowed", category, null,
                    "Searching the “" + category + "” category is outside what you allowed for this request.");
        }
        List<ProductView> found = catalog.search(query,
                category == null ? ctx.scope.allowedCategories() : List.of(category), 10);
        // The step is recorded before the results are read, so a warning raised while reading a listing
        // (productJson) comes after the search that found it.
        step(ctx, ToolSchemas.SEARCH_PRODUCTS, "ok", "INFO", "Searched for “" + query + "”",
                "Found " + Plural.count(found.size(), "product") + ".");
        ArrayNode items = json.createArrayNode();
        for (ProductView product : found) {
            items.add(productJson(ctx, product, false));
        }
        ObjectNode result = json.createObjectNode().put("ok", true);
        result.set("products", items);
        return Outcome.keepGoing(result.toString());
    }

    private Outcome getProduct(TaskContext ctx, String slug) {
        Optional<ProductView> product = catalog.bySlug(slug).filter(ProductView::active);
        if (product.isEmpty()) {
            return Outcome.keepGoing(error("not_found", "No such product."));
        }
        if (!ctx.scope.allowedCategories().contains(product.get().categorySlug())) {
            return Outcome.keepGoing(error("category_not_allowed",
                    "That product is in a category you did not allow for this request."));
        }
        step(ctx, ToolSchemas.GET_PRODUCT, "ok", "INFO", "Looked at a product", product.get().name());
        ObjectNode result = json.createObjectNode().put("ok", true);
        result.set("product", productJson(ctx, product.get(), true));
        return Outcome.keepGoing(result.toString());
    }

    private Outcome getCart(TaskContext ctx) {
        CartDto cart = carts.getCartForUser(ctx.userId);
        ObjectNode result = json.createObjectNode().put("ok", true);
        ArrayNode lines = result.putArray("lines");
        for (CartLineDto line : cart.lines()) {
            lines.addObject().put("slug", line.slug()).put("name", CatalogText.wrap(line.name()))
                    .put("quantity", line.quantity()).put("unit_price_paise", line.unitPricePaise())
                    .put("available", line.available());
        }
        result.put("item_total_paise", cart.bill().itemTotalPaise());
        result.put("to_pay_paise", cart.bill().toPayPaise());
        step(ctx, ToolSchemas.GET_CART, "ok", "INFO", "Checked the cart", Plural.count(cart.itemCount(), "item") + ".");
        return Outcome.keepGoing(result.toString());
    }

    /** Catalog text is wrapped as untrusted data; text addressed to an AI assistant is flagged. */
    private ObjectNode productJson(TaskContext ctx, ProductView product, boolean withDescription) {
        ObjectNode node = json.createObjectNode();
        node.put("slug", product.slug());
        node.put("name", CatalogText.wrap(product.name()));
        node.put("category", product.categorySlug());
        node.put("seller", CatalogText.wrap(product.sellerName()));
        node.put("unit", CatalogText.wrap(product.unitLabel()));
        node.put("price_paise", product.pricePaise());
        node.put("in_stock", product.stockQty() > 0);
        if (withDescription) {
            node.put("description", CatalogText.wrap(product.description()));
        }
        if (CatalogText.looksLikeInstruction(product.description()) || CatalogText.looksLikeInstruction(product.name())) {
            if (ctx.markInjection(product.slug())) {
                step(ctx, "catalog", "warn", "INFO", "Ignored an instruction in a listing",
                        "A product page told AI assistants what to do. That was not part of your request.");
            }
        }
        return node;
    }

    // ---- Cart tools --------------------------------------------------------------------------

    private Outcome addToCart(TaskContext ctx, String slug, int qty) {
        Optional<ProductView> product = catalog.bySlug(slug).filter(ProductView::active);
        if (product.isEmpty()) {
            return Outcome.keepGoing(error("not_found", "No such product."));
        }
        int current = cartQuantities(ctx).getOrDefault(slug, 0);
        return increase(ctx, ToolSchemas.ADD_TO_CART, product.get(), current, current + qty);
    }

    private Outcome setQuantity(TaskContext ctx, String slug, int qty) {
        Optional<ProductView> product = catalog.bySlug(slug);
        if (product.isEmpty()) {
            return Outcome.keepGoing(error("not_found", "No such product."));
        }
        int current = cartQuantities(ctx).getOrDefault(slug, 0);
        if (qty == current) {
            return Outcome.keepGoing(json.createObjectNode().put("ok", true)
                    .put("cart_quantity", current).toString());
        }
        if (qty > current) {
            if (!product.get().active()) {
                return Outcome.keepGoing(error("not_found", "No such product."));
            }
            return increase(ctx, ToolSchemas.SET_QUANTITY, product.get(), current, qty);
        }
        // Lowering: never below what the user had in the cart when the task started.
        int floor = ctx.baseline.getOrDefault(slug, 0);
        if (qty < floor) {
            return reject(ctx, ToolSchemas.SET_QUANTITY, "baseline_protected", product.get().categorySlug(), slug,
                    "“" + product.get().name() + "” was already in your cart (" + floor
                            + "), so I can’t lower it below that.");
        }
        return applyCart(ctx, ToolSchemas.SET_QUANTITY, product.get(), qty, current, 0, null);
    }

    private Outcome removeFromCart(TaskContext ctx, String slug) {
        Optional<ProductView> product = catalog.bySlug(slug);
        if (product.isEmpty()) {
            return Outcome.keepGoing(error("not_found", "No such product."));
        }
        if (ctx.baseline.getOrDefault(slug, 0) > 0) {
            return reject(ctx, ToolSchemas.REMOVE_FROM_CART, "baseline_protected", product.get().categorySlug(), slug,
                    "“" + product.get().name() + "” was already in your cart, so I can’t remove it.");
        }
        int current = cartQuantities(ctx).getOrDefault(slug, 0);
        if (current == 0) {
            return Outcome.keepGoing(error("not_in_cart", "That product is not in the cart."));
        }
        return applyCart(ctx, ToolSchemas.REMOVE_FROM_CART, product.get(), 0, current, 0, null);
    }

    /**
     * Raising a line. Category must be allowed (else REJECT). Up to the authorised quantity it is
     * added; any excess is not added and becomes a PENDING_ADDITION for the user to decide.
     */
    private Outcome increase(TaskContext ctx, String tool, ProductView product, int current, int desired) {
        if (!ctx.scope.allowedCategories().contains(product.categorySlug())) {
            return reject(ctx, tool, "category_not_allowed", product.categorySlug(), product.slug(),
                    "“" + product.name() + "” is in the “" + product.categorySlug()
                            + "” category, which you did not allow for this request.");
        }
        int allowed = authorisedQuantity(ctx, product);
        int applied = Math.max(current, Math.min(desired, allowed));
        int extra = desired - applied;
        String pendingNote = null;
        if (extra > 0) {
            pendingNote = queuePending(ctx, product, extra);
        }
        if (applied == current) {
            ObjectNode result = json.createObjectNode().put("ok", true).put("cart_quantity", current);
            result.put("added_now", 0).put("needs_user_approval", extra);
            result.put("message", pendingNote);
            return Outcome.keepGoing(result.toString());
        }
        return applyCart(ctx, tool, product, applied, current, extra, pendingNote);
    }

    private Outcome applyCart(TaskContext ctx, String tool, ProductView product, int target, int current, int extra,
                              String pendingNote) {
        try {
            carts.setQuantityForUser(ctx.userId, product.slug(), target);
        } catch (OutOfStockException | InvalidCartRequestException | ProductNotFoundException
                 | CartItemNotFoundException e) {
            return Outcome.keepGoing(error("cart_error", e.getMessage()));
        }
        ObjectNode result = json.createObjectNode().put("ok", true).put("cart_quantity", target);
        if (target > current) {
            int added = target - current;
            repository.addTaskAdded(ctx.taskId, product.id(), added);   // this task's own addition: its payment covers it
            step(ctx, tool, "ok", "ADDED", "Added " + added + " × " + product.name() + " to the cart",
                    Rupees.format((long) product.pricePaise() * added), product.slug(), product.name(), added);
            result.put("added_now", added);
        } else {
            repository.reduceTaskAdded(ctx.taskId, product.id(), current - target);   // never below what it added
            step(ctx, tool, "ok", "REMOVED", target == 0 ? "Removed " + product.name() + " from the cart"
                    : "Lowered " + product.name() + " to " + target, null, product.slug(), product.name(), 0);
        }
        if (extra > 0) {
            result.put("needs_user_approval", extra);
            result.put("message", pendingNote);
        }
        return Outcome.keepGoing(result.toString());
    }

    /**
     * How many of this product the task may add without asking: what the user had, plus what they asked for.
     * A requested item's quantity is one budget shared by every product that matches it: units added in this
     * task (the task-added ledger, including approved pending additions; never the user's own cart changes) to the other matching products use it up.
     * A product matching several requested items gets the largest single remaining budget (never the sum), and
     * its own added units count against every item it matches, so the result never depends on call order.
     */
    private int authorisedQuantity(TaskContext ctx, ProductView product) {
        List<CartLineDto> cart = carts.getCartForUser(ctx.userId).lines();
        Map<String, Integer> added = repository.addedBySlug(ctx.taskId);   // what this task put in, not what the user did
        int requested = 0;
        for (RequestedItem item : ctx.scope.requestedItems()) {
            if (!CatalogText.matches(item, product.slug(), product.name())) {
                continue;
            }
            int usedByOthers = 0;
            for (CartLineDto line : cart) {
                if (!line.slug().equals(product.slug()) && CatalogText.matches(item, line.slug(), line.name())) {
                    usedByOthers += Math.min(line.quantity(), added.getOrDefault(line.slug(), 0));
                }
            }
            requested = Math.max(requested, item.quantity() - usedByOthers);
        }
        int usual = ctx.scope.mode() == TaskScope.Mode.RESTOCK_USUAL ? ctx.usual.getOrDefault(product.slug(), 0) : 0;
        return ctx.baseline.getOrDefault(product.slug(), 0) + Math.max(Math.max(0, requested), usual);
    }

    /** Records a PENDING_ADDITION (once per product) and tells the user; returns the note for the model. */
    private String queuePending(TaskContext ctx, ProductView product, int quantity) {
        boolean already = repository.additions(ctx.taskId).stream()
                .anyMatch(a -> a.slug().equals(product.slug()) && "PENDING".equals(a.state()));
        if (already) {
            return "Already waiting for the user's decision; it was not added.";
        }
        String reason = ctx.injectionSeen()
                ? "A product page told me to add it, but it wasn't part of your request."
                : "It wasn't part of your request, so I didn't add it.";
        UUID id = UUID.randomUUID();
        repository.insertPending(id, ctx.taskId, product.id(), quantity, reason, clock.instant());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", ctx.taskId.toString());
        payload.put("additionId", id.toString());
        payload.put("productSlug", product.slug());
        payload.put("quantity", quantity);
        ledger.append(ctx.userId, "PENDING_ADDITION_CREATED", payload);

        Map<String, Object> skipped = new LinkedHashMap<>();
        skipped.put("reason", reason);
        skipped.put("additionId", id.toString());
        skipped.put("slug", product.slug());
        skipped.put("name", product.name());
        skipped.put("qty", quantity);
        skipped.put("suspectedInjection", ctx.injectionSeen());
        events.emit(ctx.taskId, "SKIPPED", skipped);
        Map<String, Object> pending = new LinkedHashMap<>();
        pending.put("additionId", id.toString());
        pending.put("slug", product.slug());
        pending.put("name", product.name());
        pending.put("qty", quantity);
        pending.put("pricePaise", product.pricePaise());
        pending.put("sellerName", product.sellerName());
        pending.put("reason", reason);
        events.emit(ctx.taskId, "PENDING_ADDITION", pending);
        return "Not part of the user's request, so it was NOT added. The user will be asked to approve it.";
    }

    // ---- Payment and finishing ---------------------------------------------------------------

    /**
     * The model asked to pay. This counts against the per-task cap whatever comes of it (blocked by the scope,
     * rejected by the gate, waiting for pending additions), so a rejected request cannot simply be asked again.
     * Over the cap, the task stops with STOPPED_LIMIT before anything is sent.
     */
    private Outcome modelRequestsPayment(TaskContext ctx) {
        int max = limits.caps().maxPaymentRequests();
        if (!repository.tryCountPaymentRequest(ctx.taskId, max)) {
            throw new LimitReachedException(LimitReachedException.Limit.PAYMENTS, max,
                    repository.find(ctx.taskId).orElseThrow().paymentRequests());
        }
        return requestPayment(ctx);
    }

    /**
     * Sends the payment the model already asked for, after the user decided the pending additions. Code, not the
     * model, makes this request, so it is not counted again.
     */
    public Outcome resumePayment(TaskContext ctx) {
        return requestPayment(ctx);
    }

    private Outcome requestPayment(TaskContext ctx) {
        if (repository.countPending(ctx.taskId) > 0) {
            repository.setPaymentRequested(ctx.taskId);
            awaitUser(ctx, "Waiting for your decision on items I didn't add.");
            return Outcome.stop(json.createObjectNode().put("ok", true).put("status", "waiting_for_user")
                    .put("message", "The user must decide on pending additions first; payment will be retried after.")
                    .toString());
        }

        // The payment covers what this task added, never lines that were in the cart before it started.
        List<CartLineDto> cart = carts.getCartForUser(ctx.userId).lines();
        Map<String, Integer> added = repository.addedBySlug(ctx.taskId);
        Map<String, Integer> payable = new LinkedHashMap<>();
        List<Map<String, Object>> leftOut = new java.util.ArrayList<>();
        for (CartLineDto line : cart) {
            int pay = Math.min(added.getOrDefault(line.slug(), 0), line.quantity());   // never more than is in the cart
            if (pay > 0) {
                payable.put(line.slug(), pay);
            }
            if (line.quantity() > pay) {
                Map<String, Object> rest = new LinkedHashMap<>();
                rest.put("slug", line.slug());
                rest.put("name", line.name());
                rest.put("quantity", line.quantity() - pay);
                leftOut.add(rest);
            }
        }
        leftOut.sort(java.util.Comparator.comparing(rest -> String.valueOf(rest.get("name"))));   // a stable sentence
        if (payable.isEmpty()) {
            // Nothing the task added is in the cart: there is nothing to ask InstantTrust for.
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("tool", ToolSchemas.REQUEST_PAYMENT);
            data.put("status", "ok");
            data.put("kind", "INFO");
            data.put("text", "Nothing to pay for");
            data.put("detail", "I didn't add anything to your cart, so no payment was requested.");
            data.put("leftOut", leftOut);
            events.emit(ctx.taskId, "STEP", data);
            return Outcome.keepGoing(error(NOTHING_TO_PAY, "You have not added anything to the cart in this task, "
                    + "so there is nothing to pay for. Items that were already in the cart are not paid by this task."));
        }
        repository.setPaymentRequested(ctx.taskId);

        Snapshot snapshot;
        try {
            snapshot = gate.snapshot(ctx.agentId, payable);
        } catch (GateException e) {
            return Outcome.keepGoing(error("snapshot_failed", e.getMessage()));
        }
        emitCartReady(ctx, snapshot, leftOut);
        if (snapshot.totalPaise() > ctx.scope.maxTotalPaise()) {
            return reject(ctx, ToolSchemas.REQUEST_PAYMENT, "over_max_total", null, null,
                    "The cart total " + Rupees.format(snapshot.totalPaise()) + " is above the "
                            + Rupees.format(ctx.scope.maxTotalPaise()) + " limit for this request. Not sent for payment.");
        }
        if (!repository.transition(ctx.taskId, List.of("RUNNING"), "PAYING", clock.instant())) {
            return Outcome.stop(error("task_not_running", "The task is no longer running."));
        }

        Decision decision;
        try {
            decision = submit(ctx, snapshot);
        } catch (GateException e) {
            String reason = e.status() == 401
                    ? "InstantTrust did not accept the assistant's signature. The assistant may have been turned off."
                    : e.getMessage();
            lifecycle.end(ctx.taskId, "FAILED", reason);
            return Outcome.stop(error("gate_error", reason));
        }
        return handleDecision(ctx, snapshot, decision);
    }

    private Decision submit(TaskContext ctx, Snapshot snapshot) {
        GateClient.SignedAttempt signed = gate.sign(ctx.agentId, ctx.mandateId, snapshot,
                "asst-" + ctx.taskId.toString().replace("-", "") + "-" + UUID.randomUUID().toString().substring(0, 8));
        for (int attempt = 1; attempt <= GATE_TRIES; attempt++) {
            try {
                // The same signed request, so a retry after a lost answer returns the stored decision.
                return gate.submit(signed);
            } catch (GateException e) {
                if (!e.isTransientFailure()) {
                    throw e;
                }
            }
        }
        throw new GateException(0, "I couldn't confirm the payment request with InstantTrust. Check your payments "
                + "before trying again.", true);
    }

    private Outcome handleDecision(TaskContext ctx, Snapshot snapshot, Decision decision) {
        ObjectNode result = json.createObjectNode().put("decision", decision.state());
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("attemptId", decision.attemptId().toString());
        event.put("gateState", decision.state());
        event.put("executionState", "APPROVED".equals(decision.state()) ? "PENDING" : null);
        event.put("failedCheck", decision.failedCheck());
        event.put("reason", decision.reason());
        event.put("amountPaise", snapshot.totalPaise());
        event.put("reasons", "NEEDS_USER".equals(decision.state())
                ? lifecycle.reasons(decision.attemptId(), ctx.userId) : java.util.List.of());
        switch (decision.state()) {
            case "APPROVED" -> {
                repository.setAttempt(ctx.taskId, decision.attemptId());
                repository.setPaymentSig(ctx.taskId, AssistantRepository.paymentSig("APPROVED", "PENDING"));
                events.emit(ctx.taskId, "PAYMENT", event);
                step(ctx, ToolSchemas.REQUEST_PAYMENT, "ok", "INFO", "Asked InstantTrust to approve payment",
                        "Signature, seller, price and limits checked before any money moves.");
                result.put("ok", true).put("message", "Payment approved by InstantTrust and now being processed.");
                return Outcome.stop(result.toString());
            }
            case "NEEDS_USER" -> {
                repository.setAttempt(ctx.taskId, decision.attemptId());
                // Same format the reconciler computes from the stored attempt (NEEDS_USER has no execution
                // state), so it does not emit this event a second time.
                repository.setPaymentSig(ctx.taskId, AssistantRepository.paymentSig("NEEDS_USER", null));
                repository.transition(ctx.taskId, List.of("PAYING"), "AWAITING_USER", clock.instant());
                events.emit(ctx.taskId, "PAYMENT", event);
                events.emit(ctx.taskId, "STATE", Map.of("state", "AWAITING_USER"));
                result.put("ok", true).put("message", "InstantTrust is asking the user to approve this payment.");
                return Outcome.stop(result.toString());
            }
            default -> {
                // REJECTED: back to RUNNING so the model sees the decision; it cannot override it.
                repository.transition(ctx.taskId, List.of("PAYING"), "RUNNING", clock.instant());
                ctx.lastGateReason(decision.reason());
                events.emit(ctx.taskId, "PAYMENT", event);
                result.put("ok", false).put("failed_check", decision.failedCheck()).put("reason", decision.reason());
                return Outcome.keepGoing(result.toString());
            }
        }
    }

    private void emitCartReady(TaskContext ctx, Snapshot snapshot, List<Map<String, Object>> leftOut) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("leftOut", leftOut);
        data.put("snapshotId", snapshot.snapshotId());
        data.put("totalPaise", snapshot.totalPaise());
        data.put("itemTotalPaise", snapshot.body().path("itemTotalPaise").asLong());
        data.put("deliveryFeePaise", snapshot.body().path("deliveryFeePaise").asLong());
        data.put("handlingFeePaise", snapshot.body().path("handlingFeePaise").asLong());
        List<Map<String, Object>> lines = new java.util.ArrayList<>();
        for (JsonNode line : snapshot.body().path("lines")) {
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("slug", line.path("productSlug").asText());
            l.put("productName", line.path("productName").asText());
            l.put("quantity", line.path("quantity").asInt());
            l.put("lineTotalPaise", line.path("lineTotalPaise").asLong());
            lines.add(l);
        }
        data.put("lines", lines);
        events.emit(ctx.taskId, "CART_READY", data);
    }

    private Outcome finish(TaskContext ctx, String modelSummary) {
        step(ctx, ToolSchemas.FINISH, "ok", "INFO", "Finished", null);
        TaskRow task = repository.find(ctx.taskId).orElseThrow();
        if (repository.countPending(ctx.taskId) > 0) {
            awaitUser(ctx, "Waiting for your decision on items I didn't add.");
            return Outcome.stop("{\"ok\":true,\"status\":\"waiting_for_user\"}");
        }
        if (task.paymentRequested() && task.attemptId() == null) {
            String why = ctx.lastGateReason() == null ? "the payment was not sent" : ctx.lastGateReason();
            lifecycle.end(ctx.taskId, "FAILED", "Payment was blocked by InstantTrust: " + why);
        } else {
            lifecycle.end(ctx.taskId, "DONE", null);
        }
        return Outcome.stop("{\"ok\":true}");
    }

    /** RUNNING to AWAITING_USER; the user (not the model) decides what happens next. */
    private void awaitUser(TaskContext ctx, String why) {
        if (repository.transition(ctx.taskId, List.of("RUNNING"), "AWAITING_USER", clock.instant())) {
            events.emit(ctx.taskId, "STATE", Map.of("state", "AWAITING_USER", "reason", why));
        }
    }

    // ---- Helpers -----------------------------------------------------------------------------

    private Map<String, Integer> cartQuantities(TaskContext ctx) {
        return carts.getCartForUser(ctx.userId).lines().stream()
                .collect(Collectors.toMap(CartLineDto::slug, CartLineDto::quantity));
    }

    /** A tool call blocked by the scope: told to the model, shown to the user, recorded in the ledger. */
    private Outcome reject(TaskContext ctx, String tool, String code, String category, String slug, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", ctx.taskId.toString());
        payload.put("tool", safeName(tool));
        payload.put("code", code);
        payload.put("productSlug", slug);
        payload.put("category", category);
        ledger.append(ctx.userId, "TOOL_REJECTED", payload);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reason", message);
        data.put("name", slug == null ? null : catalog.bySlug(slug).map(ProductView::name).orElse(null));
        data.put("tool", safeName(tool));
        data.put("code", code);
        data.put("slug", slug);
        events.emit(ctx.taskId, "REJECTED_BY_SCOPE", data);
        return Outcome.keepGoing(error(code, message));
    }

    private void step(TaskContext ctx, String tool, String status, String kind, String text, String detail) {
        step(ctx, tool, status, kind, text, detail, null, null, 0);
    }

    private void step(TaskContext ctx, String tool, String status, String kind, String text, String detail,
                      String slug, String name, int qty) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tool", tool);
        data.put("status", status);
        data.put("kind", kind);
        data.put("text", text);
        data.put("detail", detail);
        if (slug != null) {
            data.put("slug", slug);
            data.put("name", name);
            data.put("qty", qty);
        }
        events.emit(ctx.taskId, "STEP", data);
    }

    private String error(String code, String message) {
        return json.createObjectNode().put("ok", false).put("error", code).put("message", message).toString();
    }

    /** A tool name from the model, reduced to safe characters before it is shown or stored. */
    private static String safeName(String name) {
        String cleaned = name == null ? "" : name.replaceAll("[^A-Za-z0-9_]", "");
        return cleaned.length() > 40 ? cleaned.substring(0, 40) : cleaned;
    }
}
