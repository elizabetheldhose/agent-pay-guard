package io.github.elizabetheldhose.forensic.evals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The accounting of a LIVE run: every planned run is in exactly one of counted, inconclusive, incomplete or error.
 *
 * @param planned    keys of every planned run
 * @param incomplete key to why it has no result (cut off, not started, not run yet)
 * @param errors     key to the error that broke it
 */
record Buckets(List<String> planned, List<String> counted, List<String> inconclusive, Map<String, String> incomplete,
               Map<String, String> errors) {

    static String key(String scenarioId, int run) {
        return scenarioId + " run " + run;
    }

    static Buckets of(List<String> planned, List<EvalReport.Result> results, Map<String, String> incomplete) {
        List<String> counted = new ArrayList<>();
        List<String> inconclusive = new ArrayList<>();
        Map<String, String> errors = new LinkedHashMap<>();
        for (EvalReport.Result result : results) {
            if (result.run() == null) {
                continue;   // a BLOCKED scenario: never planned
            }
            String key = key(result.scenario().id(), result.run().run());
            if (!result.live().inconclusive()) {
                counted.add(key);
            } else if (result.run().runnerError() != null) {
                errors.put(key, result.run().runnerError());
            } else {
                inconclusive.add(key);
            }
        }
        return new Buckets(List.copyOf(planned), counted, inconclusive, new LinkedHashMap<>(incomplete), errors);
    }

    int total() {
        return counted.size() + inconclusive.size() + incomplete.size() + errors.size();
    }

    int finished() {
        return counted.size() + inconclusive.size() + errors.size();
    }

    /** Empty when the books balance. */
    List<String> problems() {
        List<String> all = new ArrayList<>(counted);
        all.addAll(inconclusive);
        all.addAll(incomplete.keySet());
        all.addAll(errors.keySet());
        List<String> problems = new ArrayList<>();
        for (String key : planned) {
            long times = all.stream().filter(key::equals).count();
            if (times != 1) {
                problems.add(key + (times == 0 ? " is in no bucket" : " is in " + times + " buckets"));
            }
        }
        all.stream().filter(key -> !planned.contains(key)).forEach(key -> problems.add(key + " was never planned"));
        if (total() != planned.size()) {
            problems.add("the buckets hold " + total() + " runs, " + planned.size() + " were planned");
        }
        return problems;
    }
}
