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

    public static class Invalid extends RuntimeException {
        public Invalid(String message) {
            super(message);
        }
    }

    private static final Pattern SLUG = Pattern.compile("^[a-z0-9-]{1,120}$");
    private static final Set<String> KEYS = Set.of("mode", "requestedItems", "allowedCategories", "maxTotalPaise");
    private static final Set<String> ITEM_KEYS = Set.of("name", "slug", "quantity");

    /** Strict validation of the model's output; anything unexpected is invalid and fails the task. */
    public static TaskScope validate(JsonNode raw, Limits limits) {
        if (raw == null || !raw.isObject()) {
            throw new Invalid("The scope is not a JSON object.");
        }
        for (Iterator<String> it = raw.fieldNames(); it.hasNext(); ) {
            String field = it.next();
            if (!KEYS.contains(field)) {
                throw new Invalid("Unknown scope field: " + field);
            }
        }
        Mode mode;
        try {
            mode = Mode.valueOf(raw.path("mode").asText(""));
        } catch (IllegalArgumentException e) {
            throw new Invalid("mode must be RESTOCK_USUAL or SPECIFIC_ITEMS.");
        }

        List<RequestedItem> items = new ArrayList<>();
        JsonNode requested = raw.path("requestedItems");
        if (!requested.isArray() || requested.size() > 20) {
            throw new Invalid("requestedItems must be a list of at most 20 items.");
        }
        for (JsonNode item : requested) {
            if (!item.isObject()) {
                throw new Invalid("Each requested item must be an object.");
            }
            for (Iterator<String> it = item.fieldNames(); it.hasNext(); ) {
                if (!ITEM_KEYS.contains(it.next())) {
                    throw new Invalid("Unknown requested item field.");
                }
            }
            String name = item.path("name").isTextual() ? item.get("name").asText().strip() : "";
            String slug = item.path("slug").isTextual() ? item.get("slug").asText() : null;
            if (name.isEmpty() || name.length() > 80) {
                throw new Invalid("Each requested item needs a name of 1 to 80 characters.");
            }
            if (slug != null && !SLUG.matcher(slug).matches()) {
                throw new Invalid("A requested item slug is malformed.");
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
            throw new Invalid("SPECIFIC_ITEMS needs at least one requested item.");
        }

        JsonNode categories = raw.path("allowedCategories");
        if (!categories.isArray() || categories.isEmpty() || categories.size() > 20) {
            throw new Invalid("allowedCategories must list 1 to 20 categories.");
        }
        Set<String> allowed = new LinkedHashSet<>();
        for (JsonNode category : categories) {
            if (!category.isTextual() || !limits.mandateCategories().contains(category.asText())) {
                throw new Invalid("allowedCategories must be a subset of the categories in your limits.");
            }
            allowed.add(category.asText());
        }

        JsonNode max = raw.path("maxTotalPaise");
        if (!max.isIntegralNumber() || max.asLong() < 1) {
            throw new Invalid("maxTotalPaise must be a positive whole number of paise.");
        }
        if (max.asLong() > limits.maxTotalAllowed()) {
            throw new Invalid("maxTotalPaise is more than you have left to spend under your limits.");
        }
        return new TaskScope(mode, List.copyOf(items), List.copyOf(allowed), max.asLong());
    }
}
