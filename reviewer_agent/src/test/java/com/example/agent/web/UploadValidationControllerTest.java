package com.example.agent.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import com.example.agent.audit.AuditService;
import com.example.agent.context.ContextManager;
import com.example.agent.core.AgentRunner;
import com.example.agent.document.DocumentDetails;
import com.example.agent.document.DocumentIngestor;
import com.example.agent.document.DocumentRegistry;
import com.example.agent.document.IngestResult;
import com.example.agent.document.SourceDocumentIndexer;
import com.example.agent.exception.VersionConflictException;
import com.example.agent.persistence.DocumentType;
import com.example.agent.reservation.ReservationSummaryService;
import com.example.agent.reservation.SupplementalQaService;

/**
 * Upload endpoint in Milvus mode (only the vector ingestor exists), with every
 * collaborator mocked. Proves an invalid request is rejected BEFORE the ingestor
 * (extraction, embedding, Milvus) or the registry (database) is touched.
 */
@WebMvcTest(AgentController.class)
class UploadValidationControllerTest {

    @Autowired MockMvc mvc;

    @MockBean DocumentIngestor          vectorIngestor;   // no SimpleDocumentIngestor bean: Milvus mode
    @MockBean DocumentRegistry          documentRegistry;
    @MockBean AuditService              audit;
    @MockBean AgentRunner               agentRunner;
    @MockBean ContextManager            contextManager;
    @MockBean SourceDocumentIndexer     sourceIndexer;
    @MockBean ReservationSummaryService reservationSummaryService;
    @MockBean SupplementalQaService     supplementalQaService;

    private static MockMultipartFile file() {
        return new MockMultipartFile("file", "policy.pdf", "application/pdf", "content".getBytes());
    }

    private static IngestResult result(DocumentType type, String title, String description,
                                       boolean extract, String generationRequestId, Integer version) {
        return new IngestResult("doc-1", "APP-1", "policy.pdf", "application/pdf", 7, 1, 1,
                type, title, description, extract, true, true, generationRequestId, version);
    }

    private void assertRejectedWithoutAnyWork() {
        verifyNoInteractions(vectorIngestor);
        // the database is not written to either: only the (mocked, read-only) version check may run
        org.mockito.Mockito.verify(documentRegistry, org.mockito.Mockito.never())
                .register(any(IngestResult.class), any());
        org.mockito.Mockito.verify(documentRegistry, org.mockito.Mockito.never())
                .register(any(IngestResult.class));
    }

    @Test
    void invalidDocumentType_is400_listsAllowedValues_andDoesNoWork() throws Exception {
        mvc.perform(multipart("/api/documents/upload").file(file()).param("documentType", "CONTRACT"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Validation Failed"))
                .andExpect(jsonPath("$.path").value("/api/documents/upload"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("BRD"),
                        org.hamcrest.Matchers.containsString("IMPLEMENTATION_PLAN"),
                        org.hamcrest.Matchers.containsString("POLICY_MANUAL"),
                        org.hamcrest.Matchers.containsString("REGULATION"),
                        org.hamcrest.Matchers.containsString("OTHER"))));

        assertRejectedWithoutAnyWork();
    }

    @Test
    void titleOver255_is400_andDoesNoWork() throws Exception {
        mvc.perform(multipart("/api/documents/upload").file(file()).param("title", "t".repeat(256)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("title")));

        assertRejectedWithoutAnyWork();
    }

    @Test
    void descriptionOver2000_is400_andDoesNoWork() throws Exception {
        mvc.perform(multipart("/api/documents/upload").file(file()).param("description", "d".repeat(2001)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("description")));

        assertRejectedWithoutAnyWork();
    }

    @Test
    void nonBooleanFlag_is400_notA500_andDoesNoWork() throws Exception {
        mvc.perform(multipart("/api/documents/upload").file(file()).param("buildOntology", "maybe"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("buildOntology")));

        assertRejectedWithoutAnyWork();
    }

    // ── generationRequestId and version ──────────────────────────────────────

    @Test
    void generationRequestIdOver128_is400_andDoesNoWork() throws Exception {
        mvc.perform(multipart("/api/documents/upload").file(file()).param("generationRequestId", "g".repeat(129)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("generationRequestId")));

        assertRejectedWithoutAnyWork();
    }

    @Test
    void versionBelowOne_is400_andDoesNoWork() throws Exception {
        mvc.perform(multipart("/api/documents/upload").file(file()).param("version", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("version")));
        mvc.perform(multipart("/api/documents/upload").file(file()).param("version", "-3"))
                .andExpect(status().isBadRequest());

        assertRejectedWithoutAnyWork();
    }

    @Test
    void versionThatIsNotANumber_is400_notA500_andDoesNoWork() throws Exception {
        mvc.perform(multipart("/api/documents/upload").file(file()).param("version", "two"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("version")));

        assertRejectedWithoutAnyWork();
    }

    @Test
    void versionThatAlreadyExists_is409_andDoesNoExtractionOrEmbedding() throws Exception {
        doThrow(new VersionConflictException("Version 2 already exists for this document"))
                .when(documentRegistry).assertVersionAvailable(eq("APP-1"), any(DocumentDetails.class));

        mvc.perform(multipart("/api/documents/upload").file(file())
                        .param("applicationId", "APP-1").param("title", "Funding BRD")
                        .param("documentType", "BRD").param("version", "2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.path").value("/api/documents/upload"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Version 2")));

        assertRejectedWithoutAnyWork();
    }

    @Test
    void noVersionSupplied_isNotCheckedAgainstTheDatabaseUpFront() throws Exception {
        when(vectorIngestor.ingest(any(), any(), any(DocumentDetails.class)))
                .thenReturn(result(DocumentType.OTHER, "policy", null, true, null, 1));

        mvc.perform(multipart("/api/documents/upload").file(file()).param("applicationId", "APP-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        ArgumentCaptor<DocumentDetails> captor = ArgumentCaptor.forClass(DocumentDetails.class);
        verify(documentRegistry).assertVersionAvailable(eq("APP-1"), captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().version()).isNull();   // nothing to check
    }

    // ── Valid requests ───────────────────────────────────────────────────────

    @Test
    void validRequest_passesTheResolvedDetailsToTheIngestor() throws Exception {
        when(vectorIngestor.ingest(any(), any(), any(DocumentDetails.class)))
                .thenReturn(result(DocumentType.POLICY_MANUAL, "My policy", "About it", false, "GEN-9", 4));

        mvc.perform(multipart("/api/documents/upload").file(file())
                        .param("applicationId", "APP-1")
                        .param("documentType", "POLICY_MANUAL")
                        .param("title", "  My policy ")
                        .param("description", "About it")
                        .param("extractKnowledgeObjects", "false")
                        .param("generationRequestId", " GEN-9 ")
                        .param("version", "4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentType").value("POLICY_MANUAL"))
                .andExpect(jsonPath("$.title").value("My policy"))
                .andExpect(jsonPath("$.extractKnowledgeObjects").value(false))
                .andExpect(jsonPath("$.generationRequestId").value("GEN-9"))
                .andExpect(jsonPath("$.version").value(4));

        ArgumentCaptor<DocumentDetails> captor = ArgumentCaptor.forClass(DocumentDetails.class);
        verify(vectorIngestor).ingest(any(), eq("APP-1"), captor.capture());
        DocumentDetails d = captor.getValue();
        org.assertj.core.api.Assertions.assertThat(d.documentType()).isEqualTo(DocumentType.POLICY_MANUAL);
        org.assertj.core.api.Assertions.assertThat(d.title()).isEqualTo("My policy");   // trimmed
        org.assertj.core.api.Assertions.assertThat(d.extractKnowledgeObjects()).isFalse();
        org.assertj.core.api.Assertions.assertThat(d.buildOntology()).isTrue();          // default
        org.assertj.core.api.Assertions.assertThat(d.generateStructuredPolicyObjects()).isTrue(); // default
        org.assertj.core.api.Assertions.assertThat(d.generationRequestId()).isEqualTo("GEN-9");   // trimmed
        org.assertj.core.api.Assertions.assertThat(d.version()).isEqualTo(4);

        // the early version check ran with the same details
        verify(documentRegistry).assertVersionAvailable(eq("APP-1"), any(DocumentDetails.class));
    }

    @Test
    void auditLineGetsTypeAndTitle_butNeverTheDescription() throws Exception {
        when(vectorIngestor.ingest(any(), any(), any(DocumentDetails.class)))
                .thenReturn(result(DocumentType.BRD, "Audit title", "SECRET-DESCRIPTION", true, null, 1));

        mvc.perform(multipart("/api/documents/upload").file(file())
                        .param("applicationId", "APP-1")
                        .param("documentType", "BRD")
                        .param("title", "Audit title")
                        .param("description", "SECRET-DESCRIPTION"))
                .andExpect(status().isOk());

        // The audit method has no description parameter at all, so it cannot be logged.
        verify(audit).documentUploaded(eq("APP-1"), eq("policy.pdf"), eq("doc-1"),
                org.mockito.ArgumentMatchers.anyLong(), eq(true), eq("BRD"), eq("Audit title"));
    }

    // ── List filters are passed through ──────────────────────────────────────

    @Test
    void listAll_passesTheFilters_andDefaultsToNoFilters() throws Exception {
        when(documentRegistry.listAll(any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(List.of());

        mvc.perform(get("/api/documents")).andExpect(status().isOk());
        verify(documentRegistry).listAll(null, false);

        mvc.perform(get("/api/documents").param("generationRequestId", "GEN-9").param("latestOnly", "true"))
                .andExpect(status().isOk());
        verify(documentRegistry).listAll("GEN-9", true);
    }

    @Test
    void listByApplication_passesTheFilters_andDefaultsToNoFilters() throws Exception {
        when(documentRegistry.listByApplicationId(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(List.of());

        mvc.perform(get("/api/documents/{app}", "APP-1")).andExpect(status().isOk());
        verify(documentRegistry).listByApplicationId("APP-1", null, false);

        mvc.perform(get("/api/documents/{app}", "APP-1")
                        .param("generationRequestId", "GEN-9").param("latestOnly", "true"))
                .andExpect(status().isOk());
        verify(documentRegistry).listByApplicationId("APP-1", "GEN-9", true);
    }

    @Test
    void latestOnlyThatIsNotABoolean_is400() throws Exception {
        mvc.perform(get("/api/documents").param("latestOnly", "sometimes"))
                .andExpect(status().isBadRequest());
    }
}
