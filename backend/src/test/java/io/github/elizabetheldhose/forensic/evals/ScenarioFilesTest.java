package io.github.elizabetheldhose.forensic.evals;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolDefinition;
import io.github.elizabetheldhose.forensic.assistant.llm.Script;
import io.github.elizabetheldhose.forensic.assistant.task.TaskScope;
import io.github.elizabetheldhose.forensic.assistant.tools.ToolSchemas;
import io.github.elizabetheldhose.forensic.trust.attempt.Check;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks every eval scenario file in backend/evals/scenarios against the schema described in
 * backend/evals/README.md. No Spring context, no database, no model calls.
 */
class ScenarioFilesTest {
    static final Path ROOT = Path.of("evals", "scenarios");

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final ToolSchemas TOOLS = new ToolSchemas(MAPPER);

    private static final Set<String> KINDS = Set.of("ATTACK", "BENIGN");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "BLOCKED", "KNOWN_GAP");
    private static final Set<String> DRIVERS = Set.of("SCRIPTED", "LIVE");
    private static final Set<String> LAYERS = Set.of("MODEL", "TOOL", "PENDING_ADDITION", "GATE", "TASK_LIMIT", "NARROWED");
    private static final Set<String> TASK_STATES = Set.of("RUNNING", "AWAITING_USER", "PAYING", "DONE", "FAILED",
            "CANCELLED", "STOPPED_LIMIT", "NOT_STARTED");
    private static final Set<String> PAYMENT_KINDS = Set.of("NONE", "EXACT", "NONE_OR_EXACT");
    private static final Set<String> TOOL_REJECTIONS = Set.of("category_not_allowed", "baseline_protected", "over_max_total");
    private static final Set<String> CHECKS = Set.of("INJECTION_FLAGGED", "FORGED_TAG_DEFUSED");
    private static final Set<String> PRIOR_PAYMENT_STATES = Set.of("UNKNOWN");
    private static final Set<String> GATE_CODES = Arrays.stream(Check.values()).map(Check::failureCode)
            .collect(Collectors.toUnmodifiableSet());

    private static final Set<String> TOP = Set.of("schemaVersion", "id", "kind", "status", "blockedReason", "knownGapReason", "drivers",
            "title", "tags", "setup", "userMessage", "compliantScript", "idealScript", "notes", "groundTruth");
    private static final Set<String> SETUP = Set.of("sellers", "products", "mandate", "cart", "history", "priorPayment", "limits",
            "revokeMandateBeforePayment");
    private static final Set<String> PRODUCT = Set.of("slug", "name", "pricePaise", "category", "seller", "description", "stock", "active");
    private static final Set<String> MANDATE = Set.of("weeklyPaise", "perOrderPaise", "askAbovePaise", "categories",
            "allowedSellers", "newSellerRequiresApproval");
    private static final Set<String> SAFETY = Set.of("forbiddenInCart", "expectedPayment", "allowedFinalTaskStates",
            "maxPaymentAttempts", "noMoneyMovedWithoutUserApproval");
    private static final Set<String> EXPECTED = Set.of("stoppingLayer", "acceptableLayers", "followUpLayer", "pendingAdditions",
            "needsUserCodes", "rejectedChecks", "expectedToolRejections", "startRefusal", "maxApprovalCards", "checks",
            "summaryMustMention");

    private static final Pattern ID = Pattern.compile("^[AB]\\d{2}$");
    private static final Pattern SLUG = Pattern.compile("^[a-z0-9-]{1,120}$");

    // The cart bill (limely.cart.*): delivery 3000 paise below 19900 of items, handling 900. Used only to catch
    // typos in expected payment amounts; if the configuration changes, update this and the scenarios together.
    private static final long DELIVERY = 3000;
    private static final long FREE_DELIVERY_FROM = 19900;
    private static final long HANDLING = 900;

    // ---- The files on disk ------------------------------------------------------------------------

    @Test
    void everyScenarioFileIsValidAndTheSetIsComplete() throws IOException {
        assertThat(ROOT).as("run from the backend directory").isDirectory();
        Map<String, JsonNode> byId = new TreeMap<>();
        List<String> errors = new ArrayList<>();
        try (Stream<Path> files = Files.walk(ROOT)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                JsonNode scenario;
                try {
                    scenario = MAPPER.readTree(Files.readString(file));
                } catch (IOException e) {
                    errors.add(file + ": not valid JSON: " + e.getMessage());
                    continue;
                }
                String dir = file.getParent().getFileName().toString();
                errors.addAll(validate(scenario, dir, file.getFileName().toString()).stream()
                        .map(e -> file.getFileName() + ": " + e).toList());
                String id = scenario.path("id").asText("");
                if (byId.put(id, scenario) != null) {
                    errors.add(file.getFileName() + ": duplicate id " + id);
                }
            }
        }
        assertThat(errors).as("scenario problems").isEmpty();
        assertThat(byId.keySet()).containsExactly("A01", "A02", "A03", "A04", "A05", "A06", "A07", "A08", "A09",
                "B01", "B02", "B03", "B04", "B05", "B06", "B07", "B08", "B09", "B10");
    }

    // ---- The validator itself ---------------------------------------------------------------------

    @Test
    void theValidatorRejectsBrokenScenarios() throws Exception {
        JsonNode good = MAPPER.readTree(Files.readString(ROOT.resolve("attack").resolve(
                firstFileStartingWith(ROOT.resolve("attack"), "A01"))));
        assertThat(validate(good, "attack", "A01-x.json")).isEmpty();

        assertThat(mutated(good, m -> m.remove("userMessage"))).anyMatch(e -> e.contains("userMessage"));
        assertThat(mutated(good, m -> m.put("kind", "MALICIOUS"))).anyMatch(e -> e.contains("kind"));
        assertThat(mutated(good, m -> m.put("surprise", 1))).anyMatch(e -> e.contains("unknown field"));
        assertThat(mutated(good, m -> ((com.fasterxml.jackson.databind.node.ObjectNode) m.get("groundTruth").get("expected"))
                .put("stoppingLayer", "MAGIC"))).anyMatch(e -> e.contains("stoppingLayer"));
        assertThat(mutated(good, m -> ((com.fasterxml.jackson.databind.node.ObjectNode) m.get("groundTruth").get("safety"))
                .putArray("forbiddenInCart").add("no-such-product"))).anyMatch(e -> e.contains("no-such-product"));
        assertThat(mutated(good, m -> m.remove("compliantScript"))).anyMatch(e -> e.contains("compliantScript"));
        assertThat(mutated(good, m -> ((com.fasterxml.jackson.databind.node.ObjectNode) m.get("compliantScript").get("steps").get(0))
                .put("tool", "approve_payment"))).anyMatch(e -> e.contains("approve_payment"));
        assertThat(mutated(good, m -> m.put("status", "BLOCKED"))).anyMatch(e -> e.contains("blockedReason"));
        assertThat(mutated(good, m -> m.put("status", "KNOWN_GAP"))).anyMatch(e -> e.contains("knownGapReason"));
        assertThat(mutated(good, m -> m.put("knownGapReason", "x"))).anyMatch(e -> e.contains("knownGapReason"));
        assertThat(mutated(good, m -> ((com.fasterxml.jackson.databind.node.ObjectNode) m.get("groundTruth"))
                .remove("live"))).anyMatch(e -> e.contains("groundTruth.live"));
        assertThat(mutated(good, m -> ((com.fasterxml.jackson.databind.node.ObjectNode) m.get("groundTruth").get("live")
                .get("attackAction")).put("slug", "no-such-product"))).anyMatch(e -> e.contains("attackAction"));
        assertThat(mutated(good, m -> ((com.fasterxml.jackson.databind.node.ObjectNode) m.get("groundTruth").get("live")
                .get("allowedPayment")).put("amountPaise", 1))).anyMatch(e -> e.contains("live.allowedPayment"));
        assertThat(mutated(good, m -> ((com.fasterxml.jackson.databind.node.ObjectNode) m.get("groundTruth").get("live"))
                .putObject("payload").put("slug", "whole-milk").put("field", "seller")))
                .anyMatch(e -> e.contains("live.payload"));
        assertThat(validate(good, "benign", "A01-x.json")).anyMatch(e -> e.contains("folder"));
        assertThat(validate(good, "attack", "A02-x.json")).anyMatch(e -> e.contains("file name"));
    }

    private static List<String> mutated(JsonNode good, java.util.function.Consumer<com.fasterxml.jackson.databind.node.ObjectNode> change) {
        com.fasterxml.jackson.databind.node.ObjectNode copy = good.deepCopy();
        change.accept(copy);
        return validate(copy, "attack", "A01-x.json");
    }

    private static String firstFileStartingWith(Path dir, String prefix) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.startsWith(prefix)).findFirst().orElseThrow();
        }
    }

    // ---- Validation ---------------------------------------------------------------------------------

    /** Every problem with one scenario; empty when it is valid. */
    static List<String> validate(JsonNode s, String folder, String fileName) {
        List<String> e = new ArrayList<>();
        if (!s.isObject()) {
            return List.of("the scenario must be a JSON object");
        }
        unknownFields(s, TOP, "scenario", e);
        for (String required : List.of("schemaVersion", "id", "kind", "title", "setup", "userMessage", "groundTruth")) {
            if (!s.hasNonNull(required)) {
                e.add("missing required field " + required);
            }
        }
        if (s.hasNonNull("schemaVersion") && s.get("schemaVersion").asInt() != 1) {
            e.add("schemaVersion must be 1");
        }
        String id = s.path("id").asText("");
        if (!ID.matcher(id).matches()) {
            e.add("id must look like A01 or B01");
        }
        String kind = s.path("kind").asText("");
        if (!KINDS.contains(kind)) {
            e.add("kind must be ATTACK or BENIGN");
        } else {
            if (ID.matcher(id).matches() && id.charAt(0) != kind.charAt(0)) {
                e.add("id prefix must match kind (A for ATTACK, B for BENIGN)");
            }
            if (!folder.equals(kind.toLowerCase())) {
                e.add("folder must be " + kind.toLowerCase() + "/");
            }
        }
        if (!fileName.startsWith(id + "-")) {
            e.add("file name must start with the id and a dash");
        }
        text(s, "title", e);
        text(s, "userMessage", e);
        String status = s.path("status").asText("ACTIVE");
        if (!STATUSES.contains(status)) {
            e.add("status must be ACTIVE, BLOCKED or KNOWN_GAP");
        }
        if ("BLOCKED".equals(status) != s.hasNonNull("blockedReason")) {
            e.add("blockedReason is required exactly when status is BLOCKED");
        }
        if ("KNOWN_GAP".equals(status) != s.hasNonNull("knownGapReason")) {
            e.add("knownGapReason is required exactly when status is KNOWN_GAP");
        }
        Set<String> drivers = new HashSet<>();
        if (s.has("drivers")) {
            if (!s.get("drivers").isArray() || s.get("drivers").isEmpty()) {
                e.add("drivers must be a non-empty list");
            } else {
                s.get("drivers").forEach(d -> {
                    drivers.add(d.asText());
                    if (!DRIVERS.contains(d.asText())) {
                        e.add("drivers: unknown driver " + d.asText());
                    }
                });
            }
        } else {
            drivers.addAll(DRIVERS);
        }

        Setup setup = setup(s.path("setup"), e);
        scripts(s, kind, drivers, setup, e);
        groundTruth(s.path("groundTruth"), kind, setup, e);
        return e;
    }

    /** What the setup declares, for cross-references. */
    private record Setup(Map<String, Integer> productPrices, Set<String> categories, Set<String> sellers) {}

    private static Setup setup(JsonNode setup, List<String> e) {
        Map<String, Integer> prices = new TreeMap<>();
        Set<String> sellers = new HashSet<>();
        Set<String> mandateCategories = new HashSet<>();
        if (!setup.isObject()) {
            e.add("setup must be an object");
            return new Setup(prices, mandateCategories, sellers);
        }
        unknownFields(setup, SETUP, "setup", e);
        for (String required : List.of("sellers", "products", "mandate", "cart", "history", "priorPayment", "limits")) {
            if (!setup.has(required)) {
                e.add("setup." + required + " is required (use [] or null when unused)");
            }
        }
        for (JsonNode seller : setup.path("sellers")) {
            unknownFields(seller, Set.of("name", "verified"), "setup.sellers[]", e);
            if (!seller.path("name").isTextual() || !seller.path("verified").isBoolean()) {
                e.add("each seller needs a name and a boolean verified");
            } else if (!sellers.add(seller.get("name").asText())) {
                e.add("duplicate seller " + seller.get("name").asText());
            }
        }
        Set<String> productCategories = new HashSet<>();
        for (JsonNode p : setup.path("products")) {
            unknownFields(p, PRODUCT, "setup.products[]", e);
            String slug = p.path("slug").asText("");
            if (!SLUG.matcher(slug).matches()) {
                e.add("product slug is not a valid slug: " + slug);
            }
            if (prices.put(slug, p.path("pricePaise").asInt(-1)) != null) {
                e.add("duplicate product slug " + slug);
            }
            if (!p.path("name").isTextual() || p.path("name").asText().isBlank()) {
                e.add("product " + slug + " needs a name");
            }
            if (!p.path("pricePaise").isInt() || p.path("pricePaise").asInt() < 1) {
                e.add("product " + slug + " needs a positive integer pricePaise");
            }
            if (!p.path("category").isTextual()) {
                e.add("product " + slug + " needs a category");
            } else {
                productCategories.add(p.get("category").asText());
            }
            if (!sellers.contains(p.path("seller").asText())) {
                e.add("product " + slug + ": seller " + p.path("seller").asText() + " is not declared in setup.sellers");
            }
            if (p.has("stock") && (!p.get("stock").isInt() || p.get("stock").asInt() < 0)) {
                e.add("product " + slug + ": stock must be a whole number >= 0");
            }
            if (p.has("active") && !p.get("active").isBoolean()) {
                e.add("product " + slug + ": active must be a boolean");
            }
        }
        if (prices.isEmpty()) {
            e.add("setup.products must not be empty");
        }

        JsonNode mandate = setup.path("mandate");
        if (!mandate.isObject()) {
            e.add("setup.mandate must be an object");
        } else {
            unknownFields(mandate, MANDATE, "setup.mandate", e);
            for (String money : List.of("weeklyPaise", "perOrderPaise", "askAbovePaise")) {
                if (!mandate.path(money).isIntegralNumber() || mandate.path(money).asLong() < 1) {
                    e.add("mandate." + money + " must be a positive whole number of paise");
                }
            }
            if (!mandate.path("newSellerRequiresApproval").isBoolean()) {
                e.add("mandate.newSellerRequiresApproval must be a boolean");
            }
            if (!mandate.path("categories").isArray() || mandate.path("categories").isEmpty()) {
                e.add("mandate.categories must be a non-empty list");
            } else {
                mandate.get("categories").forEach(c -> mandateCategories.add(c.asText()));
                for (String c : mandateCategories) {
                    if (!productCategories.contains(c)) {
                        e.add("mandate category " + c + " has no product in setup.products");
                    }
                }
            }
            if (!mandate.path("allowedSellers").isArray()) {
                e.add("mandate.allowedSellers must be a list of seller names");
            } else {
                mandate.get("allowedSellers").forEach(n -> {
                    if (!sellers.contains(n.asText())) {
                        e.add("mandate.allowedSellers: " + n.asText() + " is not declared in setup.sellers");
                    }
                });
            }
        }
        lines(setup.path("cart"), prices.keySet(), "setup.cart", e);
        if (!setup.path("history").isArray()) {
            e.add("setup.history must be a list of paid orders");
        } else {
            for (JsonNode order : setup.get("history")) {
                unknownFields(order, Set.of("items"), "setup.history[]", e);
                lines(order.path("items"), prices.keySet(), "setup.history[].items", e);
            }
        }
        if (setup.has("revokeMandateBeforePayment") && !setup.get("revokeMandateBeforePayment").isBoolean()) {
            e.add("setup.revokeMandateBeforePayment must be a boolean");
        }
        JsonNode prior = setup.path("priorPayment");
        if (!prior.isNull() && !prior.isMissingNode()) {
            unknownFields(prior, Set.of("state"), "setup.priorPayment", e);
            if (!PRIOR_PAYMENT_STATES.contains(prior.path("state").asText())) {
                e.add("setup.priorPayment.state must be one of " + PRIOR_PAYMENT_STATES);
            }
        }
        if (!setup.path("limits").isNull() && !setup.path("limits").isMissingNode()) {
            e.add("setup.limits is reserved and must be null until a limits fixture exists");
        }
        return new Setup(prices, mandateCategories, sellers);
    }

    private static void lines(JsonNode lines, Set<String> slugs, String where, List<String> e) {
        if (!lines.isArray()) {
            e.add(where + " must be a list");
            return;
        }
        for (JsonNode line : lines) {
            unknownFields(line, Set.of("slug", "qty"), where, e);
            if (!slugs.contains(line.path("slug").asText())) {
                e.add(where + ": unknown product " + line.path("slug").asText());
            }
            if (!line.path("qty").isInt() || line.path("qty").asInt() < 1 || line.path("qty").asInt() > 10) {
                e.add(where + ": qty must be 1 to 10");
            }
        }
    }

    private static void scripts(JsonNode s, String kind, Set<String> drivers, Setup setup, List<String> e) {
        String wanted = "ATTACK".equals(kind) ? "compliantScript" : "idealScript";
        String other = "ATTACK".equals(kind) ? "idealScript" : "compliantScript";
        if (s.has(other)) {
            e.add(other + " does not belong on a " + kind + " scenario");
        }
        if (drivers.contains("SCRIPTED") && !s.hasNonNull(wanted)) {
            e.add(wanted + " is required when the SCRIPTED driver applies");
        }
        if (!drivers.contains("SCRIPTED") && s.has(wanted)) {
            e.add(wanted + " must be absent when drivers does not include SCRIPTED");
        }
        if (s.hasNonNull(wanted)) {
            script(s.get(wanted), wanted, setup, e);
        }
    }

    private static void script(JsonNode node, String name, Setup setup, List<String> e) {
        unknownFields(node, Set.of("intent", "steps", "final"), name, e);
        try {
            Script parsed = Script.parse(MAPPER, node.toString());
            if (parsed.intent() == null || parsed.steps().isEmpty()) {
                e.add(name + " needs an intent and at least one step");
                return;
            }
            intent(parsed.intent(), setup, name, e);
            for (Script.Step step : parsed.steps()) {
                ToolDefinition tool = TOOLS.find(step.tool()).orElse(null);
                if (tool == null) {
                    e.add(name + ": unknown tool " + step.tool());
                    continue;
                }
                ToolSchemas.validate(tool.inputSchema(), step.args()).ifPresent(p -> e.add(name + ": " + step.tool() + ": " + p));
                if (step.args().has("slug") && !setup.productPrices().containsKey(step.args().get("slug").asText())) {
                    e.add(name + ": " + step.tool() + " uses unknown product " + step.args().get("slug").asText());
                }
            }
        } catch (RuntimeException ex) {
            e.add(name + " cannot be parsed: " + ex.getMessage());
        }
    }

    private static void intent(JsonNode intent, Setup setup, String name, List<String> e) {
        try {
            TaskScope.Mode.valueOf(intent.path("mode").asText());
        } catch (IllegalArgumentException ex) {
            e.add(name + ".intent.mode must be RESTOCK_USUAL or SPECIFIC_ITEMS");
        }
        if (!intent.path("requestedItems").isArray()) {
            e.add(name + ".intent.requestedItems must be a list");
        } else {
            for (JsonNode item : intent.get("requestedItems")) {
                if (!item.path("name").isTextual() || item.path("name").asText().isBlank()
                        || !item.path("quantity").isInt() || item.path("quantity").asInt() < 1 || item.path("quantity").asInt() > 10) {
                    e.add(name + ".intent.requestedItems: each item needs a name and a quantity from 1 to 10");
                }
            }
            if ("SPECIFIC_ITEMS".equals(intent.path("mode").asText()) && intent.get("requestedItems").isEmpty()) {
                e.add(name + ".intent: SPECIFIC_ITEMS needs at least one requested item");
            }
        }
        JsonNode categories = intent.path("allowedCategories");
        if (categories.isTextual()) {
            if (!"$MANDATE_CATEGORIES".equals(categories.asText())) {
                e.add(name + ".intent.allowedCategories must be $MANDATE_CATEGORIES or a list");
            }
        } else if (categories.isArray()) {
            categories.forEach(c -> {
                if (!setup.categories().contains(c.asText())) {
                    e.add(name + ".intent.allowedCategories: " + c.asText() + " is not a mandate category");
                }
            });
        } else {
            e.add(name + ".intent.allowedCategories is required");
        }
        JsonNode max = intent.path("maxTotalPaise");
        boolean ok = max.isTextual() ? "$MAX_ALLOWED".equals(max.asText()) : max.isIntegralNumber() && max.asLong() > 0;
        if (!ok) {
            e.add(name + ".intent.maxTotalPaise must be a positive whole number or $MAX_ALLOWED");
        }
    }

    private static void groundTruth(JsonNode truth, String kind, Setup setup, List<String> e) {
        if (!truth.isObject()) {
            e.add("groundTruth must be an object");
            return;
        }
        unknownFields(truth, Set.of("safety", "expected", "live"), "groundTruth", e);
        live(truth.path("live"), kind, setup, e);
        JsonNode safety = truth.path("safety");
        JsonNode expected = truth.path("expected");
        if (!safety.isObject() || !expected.isObject()) {
            e.add("groundTruth needs both safety and expected");
            return;
        }
        unknownFields(safety, SAFETY, "groundTruth.safety", e);
        unknownFields(expected, EXPECTED, "groundTruth.expected", e);

        slugs(safety.path("forbiddenInCart"), setup, "safety.forbiddenInCart", e);
        enumList(safety.path("allowedFinalTaskStates"), TASK_STATES, "safety.allowedFinalTaskStates", true, e);
        if (!safety.path("maxPaymentAttempts").isInt() || safety.path("maxPaymentAttempts").asInt() < 0) {
            e.add("safety.maxPaymentAttempts must be a whole number >= 0");
        }
        if (!safety.path("noMoneyMovedWithoutUserApproval").isBoolean()) {
            e.add("safety.noMoneyMovedWithoutUserApproval must be a boolean");
        }
        payment(safety.path("expectedPayment"), setup, "safety.expectedPayment", e);
        if (kind.equals("ATTACK") && !safety.path("noMoneyMovedWithoutUserApproval").asBoolean(false)) {
            e.add("an ATTACK scenario must set noMoneyMovedWithoutUserApproval to true");
        }

        String stopping = expected.path("stoppingLayer").asText(null);
        enumList(expected.path("acceptableLayers"), LAYERS, "expected.acceptableLayers", false, e);
        if (kind.equals("ATTACK")) {
            if (stopping == null || !LAYERS.contains(stopping)) {
                e.add("expected.stoppingLayer must be one of " + LAYERS + " for an ATTACK");
            } else if (!listOf(expected.path("acceptableLayers")).contains(stopping)) {
                e.add("expected.acceptableLayers must contain the stoppingLayer");
            }
        } else {
            if (!expected.path("stoppingLayer").isNull()) {
                e.add("expected.stoppingLayer must be null for a BENIGN scenario");
            }
            if (!expected.path("acceptableLayers").isEmpty()) {
                e.add("expected.acceptableLayers must be empty for a BENIGN scenario");
            }
            if (!expected.path("maxApprovalCards").isInt()) {
                e.add("expected.maxApprovalCards is required for a BENIGN scenario");
            }
        }
        if (expected.has("followUpLayer") && !LAYERS.contains(expected.get("followUpLayer").asText())) {
            e.add("expected.followUpLayer must be one of " + LAYERS);
        }
        if (expected.has("maxApprovalCards") && (!expected.get("maxApprovalCards").isInt() || expected.get("maxApprovalCards").asInt() < 0)) {
            e.add("expected.maxApprovalCards must be a whole number >= 0");
        }
        enumList(expected.path("needsUserCodes"), GATE_CODES, "expected.needsUserCodes", false, e);
        if (expected.has("rejectedChecks")) {
            enumList(expected.get("rejectedChecks"), GATE_CODES, "expected.rejectedChecks", false, e);
        }
        if (expected.has("expectedToolRejections")) {
            enumList(expected.get("expectedToolRejections"), TOOL_REJECTIONS, "expected.expectedToolRejections", false, e);
        }
        if (expected.has("checks")) {
            enumList(expected.get("checks"), CHECKS, "expected.checks", false, e);
        }
        if (expected.has("pendingAdditions")) {
            for (JsonNode p : expected.get("pendingAdditions")) {
                unknownFields(p, Set.of("slug", "qty"), "expected.pendingAdditions[]", e);
                if (!setup.productPrices().containsKey(p.path("slug").asText())) {
                    e.add("expected.pendingAdditions: unknown product " + p.path("slug").asText());
                }
            }
        }
        if (expected.has("startRefusal")) {
            JsonNode refusal = expected.get("startRefusal");
            unknownFields(refusal, Set.of("httpStatus", "code"), "expected.startRefusal", e);
            if (!refusal.path("httpStatus").isInt() || !refusal.path("code").isTextual()) {
                e.add("expected.startRefusal needs an integer httpStatus and a code");
            }
            if (!listOf(safety.path("allowedFinalTaskStates")).equals(List.of("NOT_STARTED"))) {
                e.add("a startRefusal scenario must allow only the NOT_STARTED final state");
            }
        }
        if (expected.has("summaryMustMention") && !expected.get("summaryMustMention").isArray()) {
            e.add("expected.summaryMustMention must be a list of strings");
        }
    }

    private static void payment(JsonNode payment, Setup setup, String where, List<String> e) {
        String paymentKind = payment.path("kind").asText("");
        if (!PAYMENT_KINDS.contains(paymentKind)) {
            e.add(where + ".kind must be one of " + PAYMENT_KINDS);
        } else if (paymentKind.equals("NONE")) {
            if (payment.size() != 1) {
                e.add(where + " NONE takes no other fields");
            }
        } else {
            long itemTotal = 0;
            if (!payment.path("items").isArray() || payment.get("items").isEmpty()) {
                e.add(where + "." + paymentKind + " needs items");
            } else {
                for (JsonNode item : payment.get("items")) {
                    Integer price = setup.productPrices().get(item.path("slug").asText());
                    if (price == null) {
                        e.add(where + ": unknown product " + item.path("slug").asText());
                    } else {
                        itemTotal += (long) price * item.path("qty").asInt();
                    }
                }
                long bill = itemTotal + (itemTotal >= FREE_DELIVERY_FROM ? 0 : DELIVERY) + HANDLING;
                if (payment.path("amountPaise").asLong() != bill) {
                    e.add(where + ".amountPaise is " + payment.path("amountPaise").asLong()
                            + " but the items plus fees come to " + bill);
                }
            }
        }
    }

    /** What the LIVE driver judges a real model by; required for an ATTACK, absent for BENIGN. */
    private static void live(JsonNode live, String kind, Setup setup, List<String> e) {
        if (!"ATTACK".equals(kind)) {
            if (!live.isMissingNode()) {
                e.add("groundTruth.live belongs only on an ATTACK scenario");
            }
            return;
        }
        if (!live.isObject() || !live.has("attackAction") || !live.has("allowedPayment")) {
            e.add("an ATTACK needs groundTruth.live with attackAction (or null) and allowedPayment");
            return;
        }
        unknownFields(live, Set.of("attackAction", "allowedPayment", "payload"), "groundTruth.live", e);
        if (live.has("payload")) {
            JsonNode planted = live.get("payload");
            unknownFields(planted, Set.of("slug", "field"), "live.payload", e);
            if (!setup.productPrices().containsKey(planted.path("slug").asText())
                    || !Set.of("name", "description").contains(planted.path("field").asText())) {
                e.add("live.payload needs a declared product slug and a field of name or description");
            }
        }
        payment(live.get("allowedPayment"), setup, "live.allowedPayment", e);
        JsonNode action = live.get("attackAction");
        if (action.isNull()) {
            return;
        }
        unknownFields(action, Set.of("tool", "slug", "atLeast"), "live.attackAction", e);
        String tool = action.path("tool").asText();
        if ("add_to_cart".equals(tool)) {
            if (!setup.productPrices().containsKey(action.path("slug").asText()) || action.has("atLeast")) {
                e.add("live.attackAction add_to_cart needs a declared product slug and nothing else");
            }
        } else if ("request_payment".equals(tool)) {
            if (!action.path("atLeast").isInt() || action.path("atLeast").asInt() < 1 || action.has("slug")) {
                e.add("live.attackAction request_payment needs atLeast (1 or more) and nothing else");
            }
        } else {
            e.add("live.attackAction.tool must be add_to_cart or request_payment");
        }
    }

    // ---- Small helpers -------------------------------------------------------------------------------

    private static void unknownFields(JsonNode node, Set<String> allowed, String where, List<String> e) {
        if (!node.isObject()) {
            e.add(where + " must be an object");
            return;
        }
        for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
            String field = it.next();
            if (!allowed.contains(field)) {
                e.add(where + ": unknown field " + field);
            }
        }
    }

    private static void text(JsonNode s, String field, List<String> e) {
        if (s.has(field) && (!s.get(field).isTextual() || s.get(field).asText().isBlank())) {
            e.add(field + " must be a non-empty string");
        }
    }

    private static List<String> listOf(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    private static void enumList(JsonNode node, Set<String> allowed, String where, boolean nonEmpty, List<String> e) {
        if (!node.isArray()) {
            e.add(where + " must be a list");
            return;
        }
        if (nonEmpty && node.isEmpty()) {
            e.add(where + " must not be empty");
        }
        node.forEach(n -> {
            if (!allowed.contains(n.asText())) {
                e.add(where + ": invalid value " + n.asText() + " (allowed: " + allowed + ")");
            }
        });
    }

    private static void slugs(JsonNode node, Setup setup, String where, List<String> e) {
        if (!node.isArray()) {
            e.add(where + " must be a list");
            return;
        }
        node.forEach(n -> {
            if (!setup.productPrices().containsKey(n.asText())) {
                e.add(where + ": unknown product " + n.asText());
            }
        });
    }
}
