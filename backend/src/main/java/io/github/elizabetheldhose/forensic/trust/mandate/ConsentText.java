package io.github.elizabetheldhose.forensic.trust.mandate;

import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.crypto.Rupees;

import java.util.List;

/**
 * The human-readable summary a user approves. The server is the only author: clients receive it
 * from the preview endpoint, show it verbatim, and send back its hash to approve it. The same
 * inputs always produce byte-identical text.
 */
public final class ConsentText {
    private ConsentText() {
    }

    /**
     * @param unverifiedSellerNames the chosen sellers that are not verified on the platform. They may be
     *                              chosen, but the gate still asks before paying them (SELLER_UNVERIFIED),
     *                              and the consent text, hash included, says so.
     */
    public record Terms(String agentName, long weeklyLimitPaise, long perOrderLimitPaise, long askAbovePaise,
                        List<String> categoryNames, List<String> sellerNames, List<String> unverifiedSellerNames,
                        boolean newSellerRequiresApproval, int validityDays) {}

    public static String build(Terms t) {
        StringBuilder text = new StringBuilder();
        text.append("I allow \"").append(t.agentName())
                .append("\" to pay from my Limely account on my behalf, in INR, within these limits:\n");
        text.append("- At most ").append(Rupees.format(t.weeklyLimitPaise()))
                .append(" in total each week (Monday to Sunday, India time).\n");
        text.append("- At most ").append(Rupees.format(t.perOrderLimitPaise())).append(" per order.\n");
        if (t.askAbovePaise() < t.perOrderLimitPaise()) {
            text.append("- Ask me first before any order above ").append(Rupees.format(t.askAbovePaise()))
                    .append(".\n");
        }
        text.append("- Only these categories: ").append(String.join(", ", t.categoryNames())).append(".\n");
        if (!t.newSellerRequiresApproval()) {
            text.append("- Any seller.\n");
        } else if (t.sellerNames().isEmpty()) {
            text.append("- Ask me first for every seller.\n");
        } else {
            text.append("- Only these sellers without asking: ").append(String.join(", ", t.sellerNames()))
                    .append(". Ask me first for any other seller.\n");
        }
        if (!t.unverifiedSellerNames().isEmpty()) {
            text.append("- Warning: ").append(String.join(", ", t.unverifiedSellerNames()))
                    .append(t.unverifiedSellerNames().size() == 1 ? " is" : " are")
                    .append(" not verified on Limely. I will still be asked before any payment that includes ")
                    .append(t.unverifiedSellerNames().size() == 1 ? "it" : "them").append(".\n");
        } else if (!t.newSellerRequiresApproval()) {
            text.append("- Sellers that are not verified on Limely still need my approval each time.\n");
        }
        text.append("- Valid for ").append(t.validityDays()).append(" days from the moment I approve.\n");
        text.append("I can revoke this at any time from Limits.");
        return text.toString();
    }

    public static byte[] hash(String text) {
        return Hashing.sha256(text);
    }
}
