package io.github.elizabetheldhose.forensic.trust.crypto;

/**
 * Formats paise as Indian rupees, e.g. 10000000 → "₹1,00,000.00". Hand-written rather than
 * locale-based so the consent text (and therefore its hash) never changes with JDK locale data.
 */
public final class Rupees {
    private Rupees() {
    }

    public static String format(long paise) {
        if (paise < 0) {
            return "-" + format(-paise);
        }
        String rupees = Long.toString(paise / 100);
        long fraction = paise % 100;
        StringBuilder grouped = new StringBuilder();
        int length = rupees.length();
        if (length <= 3) {
            grouped.append(rupees);
        } else {
            String head = rupees.substring(0, length - 3);
            String tail = rupees.substring(length - 3);
            int first = head.length() % 2;
            if (first > 0) {
                grouped.append(head, 0, first);
            }
            for (int i = first; i < head.length(); i += 2) {
                if (!grouped.isEmpty()) {
                    grouped.append(',');
                }
                grouped.append(head, i, i + 2);
            }
            grouped.append(',').append(tail);
        }
        return "₹" + grouped + "." + (fraction < 10 ? "0" : "") + fraction;
    }
}
