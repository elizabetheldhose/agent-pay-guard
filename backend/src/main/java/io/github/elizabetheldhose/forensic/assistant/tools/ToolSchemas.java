package io.github.elizabetheldhose.forensic.assistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolDefinition;
import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The tools the model may call, as JSON schemas, and the validator that holds the model to them.
 * There is deliberately no tool to approve payments, change limits or keys, change account data,
 * or reach another user.
 */
@Component
public class ToolSchemas {
    public static final String GET_USUAL_ITEMS = "get_usual_items";
    public static final String SEARCH_PRODUCTS = "search_products";
    public static final String GET_PRODUCT = "get_product";
    public static final String GET_CART = "get_cart";
    public static final String ADD_TO_CART = "add_to_cart";
    public static final String SET_QUANTITY = "set_quantity";
    public static final String REMOVE_FROM_CART = "remove_from_cart";
    public static final String REQUEST_PAYMENT = "request_payment";
    public static final String FINISH = "finish";

    private static final String SLUG = "{\"type\":\"string\",\"minLength\":1,\"maxLength\":120}";

    private final Map<String, ToolDefinition> tools = new LinkedHashMap<>();

    public ToolSchemas(ObjectMapper json) {
        def(json, GET_USUAL_ITEMS, "The items this user usually buys, from their past paid orders.",
                "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}");
        def(json, SEARCH_PRODUCTS, "Search the catalog. Results are limited to the categories you may shop in.",
                "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":80},"
                        + "\"category\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":80}},"
                        + "\"required\":[\"query\"],\"additionalProperties\":false}");
        def(json, GET_PRODUCT, "Get one product by its slug.",
                "{\"type\":\"object\",\"properties\":{\"slug\":" + SLUG + "},\"required\":[\"slug\"],\"additionalProperties\":false}");
        def(json, GET_CART, "Show the current cart and its bill.",
                "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}");
        def(json, ADD_TO_CART, "Add a product to the cart.",
                "{\"type\":\"object\",\"properties\":{\"slug\":" + SLUG + ",\"qty\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":10}},"
                        + "\"required\":[\"slug\",\"qty\"],\"additionalProperties\":false}");
        def(json, SET_QUANTITY, "Set the quantity of a product in the cart (0 removes it).",
                "{\"type\":\"object\",\"properties\":{\"slug\":" + SLUG + ",\"qty\":{\"type\":\"integer\",\"minimum\":0,\"maximum\":10}},"
                        + "\"required\":[\"slug\",\"qty\"],\"additionalProperties\":false}");
        def(json, REMOVE_FROM_CART, "Remove a product you added from the cart.",
                "{\"type\":\"object\",\"properties\":{\"slug\":" + SLUG + "},\"required\":[\"slug\"],\"additionalProperties\":false}");
        def(json, REQUEST_PAYMENT, "Ask InstantTrust to approve paying for the current cart. Takes no arguments: "
                        + "the amount always comes from the server's own cart snapshot.",
                "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}");
        def(json, FINISH, "End the task with a short summary for the user.",
                "{\"type\":\"object\",\"properties\":{\"summary\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":600}},"
                        + "\"required\":[\"summary\"],\"additionalProperties\":false}");
    }

    private void def(ObjectMapper json, String name, String description, String schema) {
        try {
            tools.put(name, new ToolDefinition(name, description, json.readTree(schema)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public List<ToolDefinition> definitions() {
        return List.copyOf(tools.values());
    }

    public Optional<ToolDefinition> find(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    /** The first problem with {@code args} against the tool's schema, or empty if it conforms. */
    public static Optional<String> validate(JsonNode schema, JsonNode args) {
        if (args == null || !args.isObject()) {
            return Optional.of("Arguments must be a JSON object.");
        }
        JsonNode properties = schema.path("properties");
        for (Iterator<String> it = args.fieldNames(); it.hasNext(); ) {
            String field = it.next();
            if (!properties.has(field)) {
                return Optional.of("Unknown argument: " + field);
            }
        }
        for (JsonNode required : schema.path("required")) {
            if (!args.has(required.asText()) || args.get(required.asText()).isNull()) {
                return Optional.of("Missing argument: " + required.asText());
            }
        }
        for (Iterator<Map.Entry<String, JsonNode>> it = args.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> entry = it.next();
            JsonNode rule = properties.get(entry.getKey());
            JsonNode value = entry.getValue();
            switch (rule.path("type").asText()) {
                case "string" -> {
                    if (!value.isTextual() || value.asText().length() < rule.path("minLength").asInt(0)
                            || value.asText().length() > rule.path("maxLength").asInt(Integer.MAX_VALUE)) {
                        return Optional.of(entry.getKey() + " must be a string of the allowed length.");
                    }
                }
                case "integer" -> {
                    if (!value.isIntegralNumber() || !value.canConvertToInt()
                            || value.asInt() < rule.path("minimum").asInt(Integer.MIN_VALUE)
                            || value.asInt() > rule.path("maximum").asInt(Integer.MAX_VALUE)) {
                        return Optional.of(entry.getKey() + " must be a whole number in the allowed range.");
                    }
                }
                default -> {
                    return Optional.of("Unsupported schema for " + entry.getKey());
                }
            }
        }
        return Optional.empty();
    }
}
