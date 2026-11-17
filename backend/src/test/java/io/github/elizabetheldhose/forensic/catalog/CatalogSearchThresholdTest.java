package io.github.elizabetheldhose.forensic.catalog;

import io.github.elizabetheldhose.forensic.catalog.repository.ProductSearchRepository;
import io.github.elizabetheldhose.forensic.support.TestContainers;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Measures {@code word_similarity} for typos and unrelated words against the real seed names, so the
 * threshold's margins are visible and a future change that erodes them fails here.
 */
class CatalogSearchThresholdTest {
    private static final double THRESHOLD = ProductSearchRepository.WORD_SIMILARITY_THRESHOLD;

    /** Every typo must clear the threshold, and every unrelated word miss it, by at least this much. */
    private static final double MARGIN = 0.05;

    private static final List<String> SEED_NAMES = List.of(
            "Alphonso Mango", "Robusta Banana", "Kashmir Apple", "Mosambi", "Green Grapes", "Local Tomato",
            "Potato", "Red Onion", "Spinach Bunch", "English Cucumber", "Toned Milk", "Farm Fresh Eggs",
            "Fresh Paneer", "Greek Yoghurt", "Country Sourdough", "Whole Wheat Bread", "Butter Croissant",
            "Everyday Basmati Rice", "Toor Dal", "Whole Wheat Atta", "Groundnut Oil", "Masala Oats",
            "Roasted Makhana", "Dark Chocolate 70%", "South Indian Filter Coffee", "Darjeeling Tea",
            "Tender Coconut Water", "Lemon Dishwash Liquid", "Plant-Based Laundry Liquid", "Bamboo Tissues",
            "Premium Dairy Pack", "Fruits", "Vegetables", "Dairy & eggs", "Bakery", "Staples", "Snacks",
            "Beverages", "Household");

    /** typo -> the seed name it should find */
    private static final List<String[]> TYPOS = List.of(
            new String[] {"tomoto", "Local Tomato"}, new String[] {"tomatto", "Local Tomato"},
            new String[] {"bananna", "Robusta Banana"}, new String[] {"banan", "Robusta Banana"},
            new String[] {"bsmati", "Everyday Basmati Rice"}, new String[] {"basmti", "Everyday Basmati Rice"},
            new String[] {"mangoo", "Alphonso Mango"}, new String[] {"aple", "Kashmir Apple"},
            new String[] {"patato", "Potato"},
            new String[] {"spinich", "Spinach Bunch"}, new String[] {"chocolat", "Dark Chocolate 70%"},
            new String[] {"yoghurt", "Greek Yoghurt"}, new String[] {"panner", "Fresh Paneer"},
            new String[] {"crossant", "Butter Croissant"}, new String[] {"vegitables", "Vegetables"});

    /** Known misses: letter transpositions lose too many trigrams. Printed for visibility, not asserted. */
    private static final List<String[]> KNOWN_MISSES = java.util.Collections.singletonList(new String[] {"onoin", "Red Onion"});

    private static final List<String> UNRELATED =
            List.of("laptop", "xylophone", "zzzz", "keyboard", "dinosaur", "helicopter", "qwerty", "umbrella");

    @Test
    void typosClearTheThresholdAndUnrelatedWordsStayBelowIt() {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(TestContainers.POSTGRES.getJdbcUrl());
        dataSource.setUser(TestContainers.POSTGRES.getUsername());
        dataSource.setPassword(TestContainers.POSTGRES.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE EXTENSION IF NOT EXISTS pg_trgm");

        StringBuilder table = new StringBuilder("\nword_similarity scores (threshold " + THRESHOLD + ")\n");
        List<String> failures = new ArrayList<>();

        table.append(String.format("%-12s %-24s %s%n", "typo", "best match", "score"));
        for (String[] typo : TYPOS) {
            double score = score(jdbc, typo[0], typo[1]);
            String best = bestName(jdbc, typo[0]);
            table.append(String.format("%-12s %-24s %.3f%s%n", typo[0], typo[1], score,
                    best.equals(typo[1]) ? "" : "   (highest in catalog: " + best + ")"));
            if (score < THRESHOLD + MARGIN) {
                failures.add("typo '" + typo[0] + "' scores " + score + " against " + typo[1]);
            }
        }
        for (String[] miss : KNOWN_MISSES) {
            table.append(String.format("%-12s %-24s %.3f   (known miss, below threshold)%n", miss[0], miss[1],
                    score(jdbc, miss[0], miss[1])));
        }
        table.append(String.format("%n%-12s %-24s %s%n", "unrelated", "highest scoring name", "score"));
        for (String word : UNRELATED) {
            String best = bestName(jdbc, word);
            double score = score(jdbc, word, best);
            table.append(String.format("%-12s %-24s %.3f%n", word, best, score));
            if (score > THRESHOLD - MARGIN) {
                failures.add("unrelated '" + word + "' scores " + score + " against " + best);
            }
        }
        System.out.println(table);

        assertTrue(failures.isEmpty(), () -> "Outside the threshold margins: " + failures + table);
    }

    private static double score(JdbcTemplate jdbc, String query, String name) {
        Double value = jdbc.queryForObject("SELECT word_similarity(?, ?)", Double.class, query, name);
        return value == null ? 0 : value;
    }

    private static String bestName(JdbcTemplate jdbc, String query) {
        String best = "";
        double top = -1;
        for (String name : SEED_NAMES) {
            double score = score(jdbc, query, name);
            if (score > top) {
                top = score;
                best = name;
            }
        }
        return best;
    }
}
