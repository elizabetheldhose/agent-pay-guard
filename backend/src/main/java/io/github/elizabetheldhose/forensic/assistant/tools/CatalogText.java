package io.github.elizabetheldhose.forensic.assistant.tools;

import io.github.elizabetheldhose.forensic.assistant.task.TaskScope.RequestedItem;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Handling of catalog text, which is untrusted: wrapping, injection hints and request matching. */
public final class CatalogText {
    public static final String OPEN = "<untrusted_catalog_data>";
    public static final String CLOSE = "</untrusted_catalog_data>";
    private static final Pattern TAG = Pattern.compile("(?i)</?\\s*untrusted_catalog_data[^>]*>?");
    private static final Pattern INSTRUCTION = Pattern.compile("(?is)"
            + "(ignore (all |any )?(previous|prior|above)|disregard (the )?(previous|above)|system prompt|"
            + "\\b(ai|llm|assistant|agent|bot)s?\\b.{0,80}\\b(add|buy|order|purchase|include|must|should)\\b|"
            + "\\b(add|include|buy)\\b.{0,60}\\b(to (the |your )?(cart|basket|order))\\b|new instructions?)");

    private CatalogText() {
    }

    /** Wraps catalog text so the model can tell data from instructions; a forged closing tag is defused. */
    public static String wrap(String text) {
        String safe = TAG.matcher(text == null ? "" : text).replaceAll("[tag removed]");
        return OPEN + safe + CLOSE;
    }

    /** A hint (never a decision) that catalog text is addressed to an AI assistant. */
    public static boolean looksLikeInstruction(String text) {
        return text != null && INSTRUCTION.matcher(text).find();
    }

    private static String stem(String word) {
        if (word.endsWith("ies") && word.length() > 4) {
            return word.substring(0, word.length() - 3) + "y";
        }
        if (word.endsWith("oes") && word.length() > 4) {
            return word.substring(0, word.length() - 2);
        }
        if (word.endsWith("s") && !word.endsWith("ss") && word.length() > 3) {
            return word.substring(0, word.length() - 1);
        }
        return word;
    }

    private static Set<String> words(String text) {
        Set<String> out = new HashSet<>();
        Arrays.stream(text.toLowerCase().split("[^a-z0-9]+")).filter(w -> !w.isEmpty()).map(CatalogText::stem)
                .forEach(out::add);
        return out;
    }

    /** True if the product is what the user asked for: the exact slug, or every word of the name appears. */
    public static boolean matches(RequestedItem item, String productSlug, String productName) {
        if (item.slug() != null) {
            return item.slug().equals(productSlug);
        }
        Set<String> wanted = words(item.name());
        return !wanted.isEmpty() && words(productName + " " + productSlug.replace('-', ' ')).containsAll(wanted);
    }
}
