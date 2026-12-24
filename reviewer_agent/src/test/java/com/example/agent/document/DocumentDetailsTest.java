package com.example.agent.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.example.agent.exception.InvalidRequestException;
import com.example.agent.persistence.DocumentType;

class DocumentDetailsTest {

    private static DocumentDetails resolve(String type, String title, String description) {
        return DocumentDetails.resolve("plan.final.pdf", type, title, description, true, true, true);
    }

    @Test
    void nothingSupplied_usesDefaults() {
        DocumentDetails d = resolve(null, null, null);

        assertThat(d.documentType()).isEqualTo(DocumentType.OTHER);
        assertThat(d.title()).isEqualTo("plan.final");          // file name without extension
        assertThat(d.description()).isNull();
        assertThat(d.extractKnowledgeObjects()).isTrue();
        assertThat(d.buildOntology()).isTrue();
        assertThat(d.generateStructuredPolicyObjects()).isTrue();
    }

    @Test
    void defaultsFor_matchesNothingSupplied() {
        assertThat(DocumentDetails.defaultsFor("plan.final.pdf")).isEqualTo(resolve(null, null, null));
    }

    @Test
    void blankValuesAreTreatedAsMissing() {
        DocumentDetails d = resolve("   ", "   ", "   ");

        assertThat(d.documentType()).isEqualTo(DocumentType.OTHER);
        assertThat(d.title()).isEqualTo("plan.final");
        assertThat(d.description()).isNull();
    }

    @Test
    void stringsAreTrimmed() {
        DocumentDetails d = resolve("  POLICY_MANUAL ", "  My title  ", "  some text \n");

        assertThat(d.documentType()).isEqualTo(DocumentType.POLICY_MANUAL);
        assertThat(d.title()).isEqualTo("My title");
        assertThat(d.description()).isEqualTo("some text");
    }

    @Test
    void everyAllowedTypeIsAccepted() {
        for (DocumentType t : DocumentType.values()) {
            assertThat(resolve(t.name(), null, null).documentType()).isEqualTo(t);
        }
    }

    @Test
    void typeMatchingIsCaseInsensitive() {
        assertThat(resolve("brd", null, null).documentType()).isEqualTo(DocumentType.BRD);
    }

    @Test
    void invalidType_isRejectedAndListsAllowedValues() {
        assertThatThrownBy(() -> resolve("CONTRACT", null, null))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("CONTRACT")
                .hasMessageContaining("BRD")
                .hasMessageContaining("IMPLEMENTATION_PLAN")
                .hasMessageContaining("POLICY_MANUAL")
                .hasMessageContaining("REGULATION")
                .hasMessageContaining("OTHER");
    }

    @Test
    void titleOfExactly255_isAccepted_256_isRejected() {
        assertThat(resolve(null, "t".repeat(255), null).title()).hasSize(255);

        assertThatThrownBy(() -> resolve(null, "t".repeat(256), null))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("title")
                .hasMessageContaining("255");
    }

    @Test
    void titleLimitAppliesAfterTrimming() {
        // 255 real characters plus padding is fine; the padding is not counted.
        assertThat(resolve(null, "  " + "t".repeat(255) + "  ", null).title()).hasSize(255);
    }

    @Test
    void descriptionOfExactly2000_isAccepted_2001_isRejected() {
        assertThat(resolve(null, null, "d".repeat(2000)).description()).hasSize(2000);

        assertThatThrownBy(() -> resolve(null, null, "d".repeat(2001)))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("description")
                .hasMessageContaining("2000");
    }

    @Test
    void lengthIsCountedInCharactersNotUtf16Units() {
        // 255 emoji = 510 UTF-16 units but 255 characters, which is what PostgreSQL VARCHAR(255) counts.
        String emoji255 = "\uD83D\uDE00".repeat(255);
        assertThat(resolve(null, emoji255, null).title()).isEqualTo(emoji255);
    }

    @Test
    void flagsArePassedThrough() {
        DocumentDetails d = DocumentDetails.resolve("a.txt", null, null, null, false, true, false);

        assertThat(d.extractKnowledgeObjects()).isFalse();
        assertThat(d.buildOntology()).isTrue();
        assertThat(d.generateStructuredPolicyObjects()).isFalse();
    }

    @Test
    void derivedTitle_edgeCases() {
        assertThat(DocumentDetails.titleFromFileName("report.pdf")).isEqualTo("report");
        assertThat(DocumentDetails.titleFromFileName("a.b.c.docx")).isEqualTo("a.b.c");
        assertThat(DocumentDetails.titleFromFileName("README")).isEqualTo("README");
        assertThat(DocumentDetails.titleFromFileName(".gitignore")).isEqualTo(".gitignore");
        assertThat(DocumentDetails.titleFromFileName(null)).isEqualTo("unknown");
        assertThat(DocumentDetails.titleFromFileName("  ")).isEqualTo("unknown");
    }

    @Test
    void derivedTitle_isCutToColumnSize_insteadOfRejected() {
        // The user did not type this title, so a very long file name must not fail the upload.
        String longName = "n".repeat(400) + ".pdf";

        assertThat(DocumentDetails.titleFromFileName(longName)).hasSize(255);
        assertThat(DocumentDetails.resolve(longName, null, null, null, true, true, true).title()).hasSize(255);
    }

    // ── generationRequestId and version ──────────────────────────────────────

    private static DocumentDetails resolveWith(String generationRequestId, Integer version) {
        return DocumentDetails.resolve("plan.pdf", null, null, null, true, true, true, generationRequestId, version);
    }

    @Test
    void neitherGenerationRequestIdNorVersionSupplied_bothAreNull() {
        DocumentDetails d = resolve(null, null, null);

        assertThat(d.generationRequestId()).isNull();
        assertThat(d.version()).isNull();                       // null = "assign the next version"
        assertThat(DocumentDetails.defaultsFor("plan.pdf").generationRequestId()).isNull();
        assertThat(DocumentDetails.defaultsFor("plan.pdf").version()).isNull();
    }

    @Test
    void generationRequestId_isTrimmed_andBlankMeansNotSupplied() {
        assertThat(resolveWith("  GEN-2026-0042 ", null).generationRequestId()).isEqualTo("GEN-2026-0042");
        assertThat(resolveWith("   ", null).generationRequestId()).isNull();
        assertThat(resolveWith("", null).generationRequestId()).isNull();
    }

    @Test
    void generationRequestIdOf128_isAccepted_129_isRejectedNotTruncated() {
        assertThat(resolveWith("g".repeat(128), null).generationRequestId()).hasSize(128);

        assertThatThrownBy(() -> resolveWith("g".repeat(129), null))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("generationRequestId")
                .hasMessageContaining("128");
    }

    @Test
    void version_oneOrMoreIsAccepted() {
        assertThat(resolveWith(null, 1).version()).isEqualTo(1);
        assertThat(resolveWith(null, 7).version()).isEqualTo(7);
        assertThat(resolveWith(null, Integer.MAX_VALUE).version()).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void version_belowOne_isRejected() {
        assertThatThrownBy(() -> resolveWith(null, 0))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("version")
                .hasMessageContaining("1");
        assertThatThrownBy(() -> resolveWith(null, -5)).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void normalizeFilter_trimsAndTurnsBlankIntoNoFilter() {
        assertThat(DocumentDetails.normalizeFilter("  GEN-1 ")).isEqualTo("GEN-1");
        assertThat(DocumentDetails.normalizeFilter("   ")).isNull();
        assertThat(DocumentDetails.normalizeFilter(null)).isNull();
    }
}
