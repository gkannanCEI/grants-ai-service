package com.example.agent.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import com.example.agent.config.AgentProperties;
import com.example.agent.embedding.EmbeddingClient;
import com.example.agent.exception.VersionConflictException;
import com.example.agent.persistence.DocumentType;
import com.example.agent.vector.VectorDocument;
import com.example.agent.vector.VectorStore;

/**
 * Milvus-mode ingestion (DocumentIngestor) with Milvus, the embedding API and the
 * database mocked: checks that the document details reach the metadata row, and that
 * nothing about them is written into the vector store.
 */
class DocumentIngestorDetailsTest {

    private VectorStore      vectorStore;
    private DocumentRegistry registry;
    private DocumentIngestor ingestor;

    @BeforeEach
    void setUp() {
        vectorStore = mock(VectorStore.class);
        when(vectorStore.isHealthy()).thenReturn(true);

        EmbeddingClient embeddings = mock(EmbeddingClient.class);
        when(embeddings.embedBatch(anyList())).thenAnswer(inv -> {
            List<String> texts = inv.getArgument(0);
            return texts.stream().map(t -> List.of(0.1f, 0.2f, 0.3f, 0.4f)).toList();
        });

        // The real registry assigns the version; the mock behaves as if it assigned version 1.
        registry = mock(DocumentRegistry.class);
        when(registry.register(any(IngestResult.class), any()))
                .thenAnswer(inv -> ((IngestResult) inv.getArgument(0)).withVersion(1));

        AgentProperties props = new AgentProperties();
        props.getVector().setDimension(4);

        ingestor = new DocumentIngestor(new DocumentChunker(), embeddings, vectorStore, registry, props);
    }

    private static MockMultipartFile file() {
        return new MockMultipartFile("file", "Grant Policy.txt", "text/plain",
                "Eligible applicants must be registered non-profits.".getBytes(StandardCharsets.UTF_8));
    }

    private IngestResult registeredResult(Integer expectedRequestedVersion) {
        ArgumentCaptor<IngestResult> captor = ArgumentCaptor.forClass(IngestResult.class);
        if (expectedRequestedVersion == null) {
            verify(registry).register(captor.capture(), isNull());
        } else {
            verify(registry).register(captor.capture(), eq(expectedRequestedVersion));
        }
        return captor.getValue();
    }

    @Test
    void detailsAreCarriedOntoTheResultAndTheRegisteredRow() {
        DocumentDetails details = DocumentDetails.resolve("Grant Policy.txt", "REGULATION",
                "  Eligibility rules ", "Covers who may apply.", false, true, false);

        IngestResult result = ingestor.ingest(file(), "APP-1", details);

        IngestResult registered = registeredResult(null);
        assertThat(registered.documentType()).isEqualTo(DocumentType.REGULATION);
        assertThat(registered.title()).isEqualTo("Eligibility rules");
        assertThat(registered.description()).isEqualTo("Covers who may apply.");
        assertThat(registered.extractKnowledgeObjects()).isFalse();
        assertThat(registered.buildOntology()).isTrue();
        assertThat(registered.generateStructuredPolicyObjects()).isFalse();

        // what the caller gets back is what the registry returned (with the assigned version)
        assertThat(result).isEqualTo(registered.withVersion(1));
        assertThat(result.version()).isEqualTo(1);
    }

    @Test
    void generationRequestIdIsCarried_andTheRequestedVersionIsHandedToTheRegistry() {
        DocumentDetails details = DocumentDetails.resolve("Grant Policy.txt", "BRD", "Funding BRD", null,
                true, true, true, "GEN-7", 3);

        IngestResult result = ingestor.ingest(file(), "APP-1", details);

        // the registry, not the ingestor, decides the version: it receives the requested one
        IngestResult registered = registeredResult(3);
        assertThat(registered.generationRequestId()).isEqualTo("GEN-7");
        assertThat(registered.version()).isNull();            // not assigned yet at this point
        assertThat(result.generationRequestId()).isEqualTo("GEN-7");
    }

    @Test
    void detailsAreNeverWrittenToTheVectorStore() {
        DocumentDetails details = DocumentDetails.resolve("Grant Policy.txt", "BRD",
                "A title", "A description", true, true, true, "GEN-7", 2);

        ingestor.ingest(file(), "APP-1", details);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<VectorDocument>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).upsert(captor.capture());

        // Milvus data is unchanged: exactly the metadata keys that existed before this feature,
        // with no generation request id and no version.
        Set<String> expected = Set.of("source", "applicationId", "fileName", "mimeType", "chunkIndex", "charOffset");
        assertThat(captor.getValue()).isNotEmpty();
        for (VectorDocument doc : captor.getValue()) {
            assertThat(doc.metadata().keySet()).isEqualTo(expected);
        }
    }

    @Test
    void twoArgumentIngest_usesDefaults() {
        IngestResult result = ingestor.ingest(file(), "APP-1");

        IngestResult registered = registeredResult(null);        // no version requested
        assertThat(registered.documentType()).isEqualTo(DocumentType.OTHER);
        assertThat(registered.title()).isEqualTo("Grant Policy");   // file name without extension
        assertThat(registered.description()).isNull();
        assertThat(registered.generationRequestId()).isNull();
        assertThat(registered.extractKnowledgeObjects()).isTrue();
        assertThat(registered.buildOntology()).isTrue();
        assertThat(registered.generateStructuredPolicyObjects()).isTrue();
        assertThat(result.version()).isEqualTo(1);
    }

    // ── A failed registration must not leave searchable chunks behind ────────

    @Test
    void whenRegistrationFails_theChunksJustStoredAreRemoved_andTheErrorPropagates() {
        VersionConflictException conflict = new VersionConflictException("Version 2 already exists");
        doThrow(conflict).when(registry).register(any(IngestResult.class), any());

        assertThatThrownBy(() -> ingestor.ingest(file(), "APP-1",
                DocumentDetails.resolve("Grant Policy.txt", null, "T", null, true, true, true, null, 2)))
                .isSameAs(conflict);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<VectorDocument>> stored = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).upsert(stored.capture());
        assertThat(stored.getValue()).isNotEmpty();
        for (VectorDocument doc : stored.getValue()) {
            verify(vectorStore).delete(doc.id());
        }
    }

    @Test
    void whenRegistrationFailsAndCleanupFailsToo_theOriginalErrorStillPropagates_andCleanupStopsEarly() {
        VersionConflictException conflict = new VersionConflictException("Version 2 already exists");
        doThrow(conflict).when(registry).register(any(IngestResult.class), any());
        doThrow(new RuntimeException("milvus down")).when(vectorStore).delete(anyString());

        assertThatThrownBy(() -> ingestor.ingest(file(), "APP-1"))
                .isSameAs(conflict);

        verify(vectorStore, times(1)).delete(anyString());   // gave up after the first failure
    }

    @Test
    void whenRegistrationSucceeds_nothingIsDeleted() {
        ingestor.ingest(file(), "APP-1");

        verify(vectorStore, never()).delete(anyString());
    }
}
