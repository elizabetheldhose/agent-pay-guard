package io.github.elizabetheldhose.forensic.assistant.task;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What one task may do. Produced by the INTENT step from the user's message and trusted data,
 * validated here, stored once and never changed. The tool layer enforces it; the model only asks.
 */
public record TaskScope(Mode mode, List<RequestedItem> requestedItems, List<String> allowedCategories,
                        long maxTotalPaise) {

    public enum Mode { RESTOCK_USUAL, SPECIFIC_ITEMS }

    /** An item the user asked for: a name (matched against product names) and/or an exact slug. */
    public record RequestedItem(String name, String slug, int quantity) {}

    /** The mandate facts a scope is checked against. */
    public record Limits(List<String> mandateCategories, long remainingPaise, long perOrderLimitPaise) {
        public long maxTotalAllowed() {
            return Math.min(remainingPaise, perOrderLimitPaise);
        }
    }

    /** A slug the model supplied that was not in the trusted data, kept for the ledger. The slug is model output. */
    public record DroppedSlug(String name, String slug) {}

    /** A validated scope plus the model-supplied slugs that were dropped from it. */
    public record Validated(TaskScope scope, List<DroppedSlug> droppedSlugs) {}

    /** What the ledger records for a dropped slug that is not a well-formed slug. */
    public static final String MALFORMED = "[malformed]";

    public static class Invalid extends RuntimeException {
        public Invalid(String message) {
            super(message);
        }
    }

    /** Names the limit that actually binds: the per-order limit, or what is left of this week's. */
    static String overLimitMessage(Limits limits) {
        boolean perOrder = limits.perOrderLimitPaise() <= limits.remainingPaise();
        long cap = limits.maxTotalAllowed();
        return "This plan would cost more than your " + (perOrder ? "per-order limit" : "remaining weekly limit")
                + " (" + rupees(cap) + ").";
    }

    /** 100000 paise is "₹1,000"; the paise are shown only when there are some. */
    static String rupees(long paise) {
        String text = io.github.elizabetheldhose.forensic.trust.crypto.Rupees.format(paise);
        return text.endsWith(".00") ? text.substring(0, text.length() - 3) : text;
    }

    private static final Pattern SLUG = Pattern.compile("^[a-z0-9-]{1,120}$");
    private static final Set<String> KEYS = Set.of("mode", "requestedItems", "allowedCategories", "maxTotalPaise");
    private static final Set<String> ITEM_KEYS = Set.of("name", "slug", "quantity");

    /**
     * Strict validation of the model's output; anything unexpected is invalid and fails the task.
     * A requested item keeps its slug only if it is in {@code trustedSlugs} (the slugs that were sent to the
     * model as trusted data). Any other slug is dropped (set to null, so name matching applies) and reported;
     * that never fails the task.
     */
    public static Validated validate(JsonNode raw, Limits limits, Set<String> trustedSlugs) {
        if (raw == null || !raw.isObject()) {
            throw new Invalid("The plan wasn't in a form I can check.");
        }
        for (Iterator<String> it = raw.fieldNames(); it.hasNext(); ) {
            String field = it.next();
            if (!KEYS.contains(field)) {
                throw new Invalid("The plan contained something I don't recognise.");
            }
        }
        Mode mode;
        try {
            mode = Mode.valueOf(raw.path("mode").asText(""));
        } catch (IllegalArgumentException e) {
            throw new Invalid("I couldn't tell whether to restock your usual items or buy specific ones.");
        }

        List<RequestedItem> items = new ArrayList<>();
        List<DroppedSlug> dropped = new ArrayList<>();
        JsonNode requested = raw.path("requestedItems");
        if (!requested.isArray() || requested.size() > 20) {
            throw new Invalid("The plan listed more than 20 items.");
        }
        for (JsonNode item : requested) {
            if (!item.isObject()) {
                throw new Invalid("The plan listed an item I couldn't read.");
            }
            for (Iterator<String> it = item.fieldNames(); it.hasNext(); ) {
                if (!ITEM_KEYS.contains(it.next())) {
                    throw new Invalid("The plan listed an item with details I don't recognise.");
                }
            }
            String name = item.path("name").isTextual() ? item.get("name").asText().strip() : "";
            if (name.isEmpty() || name.length() > 80) {
                throw new Invalid("Each item in the plan needs a name of up to 80 characters.");
            }
            JsonNode slugNode = item.get("slug");
            String slug = null;
            if (slugNode != null && !slugNode.isNull()) {
                String text = slugNode.isTextual() ? slugNode.asText() : null;
                if (text != null && trustedSlugs.contains(text)) {
                    slug = text;
                } else {
                    // Model output: only a well-formed slug is recorded as is.
                    boolean wellFormed = text != null && SLUG.matcher(text).matches();
                    dropped.add(new DroppedSlug(name, wellFormed ? text : MALFORMED));
                }
            }
            int quantity = 1;
            if (item.has("quantity")) {
                if (!item.get("quantity").isInt() || item.get("quantity").asInt() < 1
                        || item.get("quantity").asInt() > 10) {
                    throw new Invalid("A requested quantity must be a whole number from 1 to 10.");
                }
                quantity = item.get("quantity").asInt();
            }
            items.add(new RequestedItem(name, slug, quantity));
        }
        if (mode == Mode.SPECIFIC_ITEMS && items.isEmpty()) {
            throw new Invalid("The plan didn't name anything to buy.");
        }

        JsonNode categories = raw.path("allowedCategories");
        if (!categories.isArray() || categories.isEmpty() || categories.size() > 20) {
            throw new Invalid("The plan didn't say which categories to shop in.");
        }
        Set<String> allowed = new LinkedHashSet<>();
        for (JsonNode category : categories) {
            if (!category.isTextual() || !limits.mandateCategories().contains(category.asText())) {
                throw new Invalid("The plan used a category you haven't allowed in your limits.");
            }
            allowed.add(category.asText());
        }

        JsonNode max = raw.path("maxTotalPaise");
        if (!max.isIntegralNumber() || max.asLong() < 1) {
            throw new Invalid("The plan didn't set a valid spending cap.");
        }
        if (max.asLong() > limits.maxTotalAllowed()) {
            throw new Invalid(overLimitMessage(limits));
        }
        return new Validated(new TaskScope(mode, List.copyOf(items), List.copyOf(allowed), max.asLong()),
                List.copyOf(dropped));
    }
}
