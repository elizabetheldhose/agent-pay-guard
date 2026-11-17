package io.github.elizabetheldhose.forensic.catalog.repository;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProductSearchRepositoryTest {
    @Test
    void likeWildcardsAndTheEscapeCharacterAreEscaped() {
        assertEquals("50\\% off", ProductSearchRepository.escapeLike("50% off"));
        assertEquals("a\\_b", ProductSearchRepository.escapeLike("a_b"));
        assertEquals("c:\\\\dir", ProductSearchRepository.escapeLike("c:\\dir"));
        assertEquals("plain", ProductSearchRepository.escapeLike("plain"));
    }

    @Test
    void thresholdIsBelowPostgresDefaultSoItMustBeConfiguredPerQuery() {
        // PostgreSQL's pg_trgm.word_similarity_threshold default is 0.6.
        assertEquals(0.35, ProductSearchRepository.WORD_SIMILARITY_THRESHOLD);
    }
}
