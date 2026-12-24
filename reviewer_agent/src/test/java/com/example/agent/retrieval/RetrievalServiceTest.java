package com.example.agent.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.example.agent.document.DocumentRegistry;
import com.example.agent.embedding.EmbeddingClient;
import com.example.agent.vector.VectorDocument;
import com.example.agent.vector.VectorStore;

class RetrievalServiceTest {

    private static final List<Float> QUERY_VECTOR = List.of(0.1f, 0.2f, 0.3f);
    private static final String QUESTION = "What is the maximum grant amount?";
    private static final int TOP_K = RetrievalService.DEFAULT_TOP_K;

    private VectorStore      vectorStore;
    private EmbeddingClient  embeddings;
    private DocumentRegistry registry;
    private RetrievalService service;

    @BeforeEach
    void setUp() {
        vectorStore = mock(VectorStore.class);
        embeddings  = mock(EmbeddingClient.class);
        registry    = mock(DocumentRegistry.class);
        when(vectorStore.isHealthy()).thenReturn(true);
        when(embeddings.embed(QUESTION)).thenReturn(QUERY_VECTOR);
        when(registry.supersededDocumentIds(any())).thenReturn(Set.of());   // nothing superseded unless a test says so
        service = new RetrievalService(vectorStore, embeddings, registry);
    }

    private static VectorDocument hit(String id, String content, String applicationId) {
        return new VectorDocument(id, content, null,
                Map.of("source", "doc-1", "applicationId", applicationId), 0.9f);
    }

    // ── No Application ID: search everything ────────────────────────────────

    @Test
    void noApplicationId_searchesAllDocuments_andPutsTheContextInThePrompt() {
        when(vectorStore.search(QUERY_VECTOR, TOP_K, null, Set.of())).thenReturn(List.of(
                hit("doc-1_chunk_0", "The maximum grant amount is $250,000.", "APP-001"),
                hit("doc-2_chunk_3", "Applicants must be registered non-profits.", "GRANTS_KNOWLEDGE_BASE")));

        String message = service.buildGroundedMessage(null, QUESTION);

        assertThat(message).contains("DOCUMENT CONTEXT");
        assertThat(message).contains("The maximum grant amount is $250,000.");
        assertThat(message).contains("Applicants must be registered non-profits.");  // from a different application
        assertThat(message).contains("Question: " + QUESTION);
        // unscoped search: no application filter was applied
        verify(vectorStore).search(QUERY_VECTOR, TOP_K, null, Set.of());
    }

    @Test
    void blankApplicationId_isTreatedLikeNone() {
        when(vectorStore.search(QUERY_VECTOR, TOP_K, null, Set.of()))
                .thenReturn(List.of(hit("d_chunk_0", "Some text.", "APP-001")));

        assertThat(service.buildGroundedMessage("   ", QUESTION)).contains("DOCUMENT CONTEXT");
        verify(vectorStore).search(QUERY_VECTOR, TOP_K, null, Set.of());
    }

    @Test
    void noApplicationId_andNothingFound_passesTheQuestionThroughUnchanged() {
        when(vectorStore.search(QUERY_VECTOR, TOP_K, null, Set.of())).thenReturn(List.of());

        assertThat(service.buildGroundedMessage(null, QUESTION)).isEqualTo(QUESTION);
    }

    @Test
    void noApplicationId_andVectorStoreDown_passesTheQuestionThroughAndSkipsEmbedding() {
        when(vectorStore.isHealthy()).thenReturn(false);

        assertThat(service.buildGroundedMessage(null, QUESTION)).isEqualTo(QUESTION);
        verifyNoInteractions(embeddings);
    }

    @Test
    void noApplicationId_andVectorModeOff_passesTheQuestionThrough() {
        RetrievalService vectorOff = new RetrievalService(null, null, registry);

        assertThat(vectorOff.buildGroundedMessage(null, QUESTION)).isEqualTo(QUESTION);
    }

    @Test
    void noApplicationId_andSearchThrows_neverFailsTheChatTurn() {
        when(vectorStore.search(QUERY_VECTOR, TOP_K, null, Set.of()))
                .thenThrow(new RuntimeException("milvus timeout"));

        assertThat(service.buildGroundedMessage(null, QUESTION)).isEqualTo(QUESTION);
    }

    // ── With an Application ID: scoped search ────────────────────────────────

    @Test
    void withApplicationId_searchIsScopedToThatApplication() {
        when(vectorStore.search(QUERY_VECTOR, TOP_K, "APP-001", Set.of()))
                .thenReturn(List.of(hit("d_chunk_0", "Scoped text.", "APP-001")));

        String message = service.buildGroundedMessage("APP-001", QUESTION);

        assertThat(message).contains("application APP-001").contains("Scoped text.");
        verify(vectorStore).search(QUERY_VECTOR, TOP_K, "APP-001", Set.of());
    }

    @Test
    void withApplicationId_andNothingIndexed_stillExplainsThatNothingIsIndexedForIt() {
        when(vectorStore.search(QUERY_VECTOR, TOP_K, "APP-404", Set.of())).thenReturn(List.of());

        String message = service.buildGroundedMessage("APP-404", QUESTION);

        assertThat(message).contains("no indexed documents were").contains("APP-404");
    }

    @Test
    void retrieve_withBlankApplicationId_stillReturnsEmpty_forTheOtherCallers() {
        // SupplementalQaService relies on retrieve(...) being scoped; it must never go global.
        assertThat(service.retrieve(" ", QUESTION).hasContext()).isFalse();
        assertThat(service.retrieve(" ", QUESTION, true).hasContext()).isFalse();
        verifyNoInteractions(vectorStore, embeddings, registry);
    }

    // ── Versions: only the latest version is searched unless asked otherwise ─

    @Test
    void byDefault_supersededVersionsAreExcludedFromTheSearch_unscoped() {
        when(registry.supersededDocumentIds(null)).thenReturn(Set.of("brd-v1"));
        when(vectorStore.search(QUERY_VECTOR, TOP_K, null, Set.of("brd-v1")))
                .thenReturn(List.of(hit("brd-v2_chunk_0", "The BRD v2 text.", "APP-001")));

        String message = service.buildGroundedMessage(null, QUESTION);

        assertThat(message).contains("The BRD v2 text.");
        verify(vectorStore).search(QUERY_VECTOR, TOP_K, null, Set.of("brd-v1"));
    }

    @Test
    void byDefault_supersededVersionsAreExcludedFromTheSearch_scopedToAnApplication() {
        when(registry.supersededDocumentIds("APP-001")).thenReturn(Set.of("brd-v1", "plan-v1"));
        when(vectorStore.search(QUERY_VECTOR, TOP_K, "APP-001", Set.of("brd-v1", "plan-v1")))
                .thenReturn(List.of(hit("brd-v2_chunk_0", "The BRD v2 text.", "APP-001")));

        assertThat(service.retrieve("APP-001", QUESTION).hasContext()).isTrue();

        // the lookup is limited to the same application, so other applications' ids are not sent
        verify(registry).supersededDocumentIds("APP-001");
        verify(vectorStore).search(QUERY_VECTOR, TOP_K, "APP-001", Set.of("brd-v1", "plan-v1"));
    }

    @Test
    void includeAllVersions_searchesEveryVersion_andDoesNotEvenAskTheRegistry() {
        when(vectorStore.search(QUERY_VECTOR, TOP_K, "APP-001", Set.of()))
                .thenReturn(List.of(hit("brd-v1_chunk_0", "The BRD v1 text.", "APP-001")));

        assertThat(service.retrieve("APP-001", QUESTION, true).hasContext()).isTrue();
        assertThat(service.buildGroundedMessage("APP-001", QUESTION, true)).contains("The BRD v1 text.");

        verifyNoInteractions(registry);
        verify(vectorStore, never()).search(any(), anyInt(), any(), org.mockito.ArgumentMatchers.argThat(
                ids -> ids != null && !ids.isEmpty()));
    }

    @Test
    void includeAllVersions_unscoped_alsoSkipsTheRegistry() {
        when(vectorStore.search(QUERY_VECTOR, TOP_K, null, Set.of()))
                .thenReturn(List.of(hit("d_chunk_0", "Some text.", "APP-001")));

        assertThat(service.buildGroundedMessage(null, QUESTION, true)).contains("DOCUMENT CONTEXT");

        verifyNoInteractions(registry);
    }

    @Test
    void ifTheSupersededLookupFails_retrievalReturnsNothing_insteadOfSilentlySearchingOldVersions() {
        when(registry.supersededDocumentIds(any())).thenThrow(new RuntimeException("db down"));

        assertThat(service.buildGroundedMessage(null, QUESTION)).isEqualTo(QUESTION);
        assertThat(service.retrieve("APP-001", QUESTION).hasContext()).isFalse();

        verify(vectorStore, never()).search(anyList(), anyInt(), any(), any());
    }

    // ── The agent's instruction must match the prompt the service builds ─────

    @Test
    void agentInstruction_tellsTheModelToAnswerFromTheDocumentContext() throws Exception {
        Properties props = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
            props.load(in);
        }
        String instruction = props.getProperty("agent.instruction");

        assertThat(instruction).contains("DOCUMENT CONTEXT");                 // marker the prompt uses
        assertThat(instruction).doesNotContain("Only read and return");       // the old extraction-only rule
        assertThat(instruction).doesNotContain("{").doesNotContain("}");     // ADK treats {x} as a state placeholder
    }
}
