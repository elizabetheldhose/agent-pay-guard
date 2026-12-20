package io.github.elizabetheldhose.forensic.assistant;

/** "1 product" / "2 products" for text the user reads. */
public final class Plural {
    private Plural() {
    }

    public static String count(long n, String one) {
        return count(n, one, one + "s");
    }

    public static String count(long n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }
}
