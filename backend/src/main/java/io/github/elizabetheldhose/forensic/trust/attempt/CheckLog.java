package io.github.elizabetheldhose.forensic.trust.attempt;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-check results of one decision, recorded in the ledger. Checks never reached are NOT_RUN. */
final class CheckLog {
    enum Result { PASS, FAIL, NEEDS_USER, SKIPPED, NOT_RUN }

    private final Map<Check, Result> results = new EnumMap<>(Check.class);
    private final Map<Check, List<String>> sellers = new EnumMap<>(Check.class);

    void pass(Check check) {
        results.put(check, Result.PASS);
    }

    void fail(Check check) {
        results.put(check, Result.FAIL);
    }

    void needsUser(Check check) {
        results.put(check, Result.NEEDS_USER);
    }

    /** A NEEDS_USER check that is about specific sellers: their names are stored next to the result. */
    void needsUser(Check check, List<String> sellerNames) {
        results.put(check, Result.NEEDS_USER);
        sellers.put(check, List.copyOf(sellerNames));
    }

    void skip(Check check) {
        results.put(check, Result.SKIPPED);
    }

    /** [{"check":"SIGNATURE","result":"PASS"}, ...] in gate order. */
    List<Map<String, Object>> toPayload() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Check check : Check.values()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("check", check.name());
            entry.put("result", results.getOrDefault(check, Result.NOT_RUN).name());
            out.add(entry);
        }
        return out;
    }

    /** [{"check":"SELLER","sellers":["Name"]}]: which sellers each NEEDS_USER seller check was about (may be empty). */
    List<Map<String, Object>> sellerReasons() {
        List<Map<String, Object>> out = new ArrayList<>();
        sellers.forEach((check, names) -> {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("check", check.name());
            entry.put("sellers", names);
            out.add(entry);
        });
        return out;
    }
}
