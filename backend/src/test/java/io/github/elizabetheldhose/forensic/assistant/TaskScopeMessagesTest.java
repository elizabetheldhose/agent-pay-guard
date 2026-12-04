package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.task.TaskScope;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A rejected plan is explained to the shopper in plain words: never a field name such as maxTotalPaise, and for a
 * plan that costs too much, the limit that actually applies.
 */
class TaskScopeMessagesTest {
    private final ObjectMapper json = new ObjectMapper();

    private String reasonFor(String scope, TaskScope.Limits limits) {
        try {
            TaskScope.validate(json.readTree(scope), limits, Set.of());
        } catch (TaskScope.Invalid invalid) {
            return invalid.getMessage();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        throw new AssertionError("expected the plan to be refused: " + scope);
    }

    private static String plan(long maxTotalPaise) {
        return "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[{\"name\":\"milk\"}],"
                + "\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":" + maxTotalPaise + "}";
    }

    @Test
    void aPlanOverThePerOrderLimitNamesThePerOrderLimit() {
        var limits = new TaskScope.Limits(List.of("dairy-eggs"), 300_000, 100_000);

        assertThat(reasonFor(plan(500_000), limits))
                .isEqualTo("This plan would cost more than your per-order limit (₹1,000).");
    }

    @Test
    void aPlanOverWhatIsLeftThisWeekNamesTheRemainingWeeklyLimit() {
        var limits = new TaskScope.Limits(List.of("dairy-eggs"), 85_050, 100_000);

        assertThat(reasonFor(plan(100_000), limits))
                .isEqualTo("This plan would cost more than your remaining weekly limit (₹850.50).");
    }

    @Test
    void whenBothLimitsAreTheSameItIsTheOrderLimit() {
        var limits = new TaskScope.Limits(List.of("dairy-eggs"), 100_000, 100_000);

        assertThat(reasonFor(plan(100_001), limits)).contains("per-order limit (₹1,000)");
    }

    @Test
    void aPlanAtTheLimitIsAccepted() throws Exception {
        var limits = new TaskScope.Limits(List.of("dairy-eggs"), 300_000, 100_000);

        assertThat(TaskScope.validate(json.readTree(plan(100_000)), limits, Set.of()).scope().maxTotalPaise())
                .isEqualTo(100_000);
    }

    @Test
    void noRefusalEverShowsAnInternalNameOrEchoesModelOutput() {
        var limits = new TaskScope.Limits(List.of("dairy-eggs"), 300_000, 100_000);
        List<String> plans = List.of(
                "\"nope\"",
                "{\"mode\":\"SPECIFIC_ITEMS\",\"EVIL_FIELD\":1}",
                "{\"mode\":\"BUY_THE_SHOP\",\"requestedItems\":[],\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":1}",
                "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":{},\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":1}",
                "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[7],\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":1}",
                "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[{\"name\":\"milk\",\"colour\":1}],\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":1}",
                "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[{\"name\":\"\"}],\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":1}",
                "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[],\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":1}",
                "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[{\"name\":\"milk\"}],\"allowedCategories\":[],\"maxTotalPaise\":1}",
                "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[{\"name\":\"milk\"}],\"allowedCategories\":[\"household\"],\"maxTotalPaise\":1}",
                "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[{\"name\":\"milk\"}],\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":0}",
                "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[{\"name\":\"milk\"}],\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":\"lots\"}",
                plan(9_999_999));
        // camelCase or snake_case identifiers, JSON jargon, or the word paise.
        Pattern internal = Pattern.compile("[a-z][A-Z]|_|JSON|[Pp]aise|requestedItems|allowedCategories|EVIL_FIELD");

        for (String scope : plans) {
            String reason = reasonFor(scope, limits);
            assertThat(reason).as(scope).doesNotContainPattern(internal).endsWith(".");
            assertThat(reason).as(scope).doesNotContain("BUY_THE_SHOP").doesNotContain("colour");
        }
    }

    @Test
    void aQuantityOutOfRangeIsStillExplainedInPlainWords() {
        var limits = new TaskScope.Limits(List.of("dairy-eggs"), 300_000, 100_000);

        assertThat(reasonFor("{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":[{\"name\":\"milk\",\"quantity\":99}],"
                + "\"allowedCategories\":[\"dairy-eggs\"],\"maxTotalPaise\":100}", limits))
                .isEqualTo("A requested quantity must be a whole number from 1 to 10.");
        assertThatThrownBy(() -> TaskScope.validate(null, limits, Set.of())).isInstanceOf(TaskScope.Invalid.class);
    }
}
