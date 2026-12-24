package com.example.agent.vector;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class MilvusFilterTest {

    @Test
    void nothingToRestrict_meansNoFilter() {
        assertThat(MilvusVectorStore.buildFilter(null, null)).isNull();
        assertThat(MilvusVectorStore.buildFilter("  ", List.of())).isNull();
        assertThat(MilvusVectorStore.buildFilter(null, Arrays.asList(null, " "))).isNull();
    }

    @Test
    void applicationOnly() {
        assertThat(MilvusVectorStore.buildFilter("APP-001", null))
                .isEqualTo("application_id == \"APP-001\"");
    }

    @Test
    void excludedDocumentsOnly_areSortedAndDeduplicated() {
        assertThat(MilvusVectorStore.buildFilter(null, Arrays.asList("b-doc", "a-doc", "b-doc")))
                .isEqualTo("source not in [\"a-doc\", \"b-doc\"]");
    }

    @Test
    void applicationAndExcludedDocuments_areCombinedWithAnd() {
        assertThat(MilvusVectorStore.buildFilter("APP-001", Set.of("doc-1")))
                .isEqualTo("application_id == \"APP-001\" and source not in [\"doc-1\"]");
    }

    @Test
    void quotesAndBackslashesCannotBreakOutOfTheStringLiteral() {
        // a quote is escaped, and so is a trailing backslash (which would otherwise escape the closing quote)
        assertThat(MilvusVectorStore.buildFilter("a\"b", null)).isEqualTo("application_id == \"a\\\"b\"");
        assertThat(MilvusVectorStore.buildFilter("end\\", null)).isEqualTo("application_id == \"end\\\\\"");
        assertThat(MilvusVectorStore.buildFilter(null, List.of("x\" or id != \"")))
                .isEqualTo("source not in [\"x\\\" or id != \\\"\"]");
    }
}
