package com.example.agent.retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.example.agent.document.DocumentRegistry;
import com.example.agent.embedding.EmbeddingClient;
import com.example.agent.vector.VectorDocument;
import com.example.agent.vector.VectorStore;

/**
 * Retrieval-augmented context builder for chat and question answering.
 *
 * Embeds the user's question and searches the vector store for the most relevant
 * chunks, then formats them into a context block that is injected into the prompt:
 * <ul>
 *   <li>with an applicationId: only chunks filed under that application are searched;</li>
 *   <li>without one: every indexed document is searched, so the user does not have to
 *       know or assign an application first.</li>
 * </ul>
 *
 * <p><b>Versions.</b> When a document has been uploaded more than once (same applicationId,
 * documentType and title), only its newest INDEXED version is searched by default, so the old
 * and new text of the same BRD are never mixed in one answer. Older versions are not deleted;
 * pass {@code includeAllVersions = true} to search them too (for example to compare years).
 *
 * Degrades gracefully: if the vector store / embedding client is unavailable
 * (e.g. {@code agent.vector.enabled=false} or Milvus down), returns empty
 * context instead of failing the chat turn.
 */
@Service
public class RetrievalService {

    private static final Logger log = LoggerFactory.getLogger(RetrievalService.class);

    /** How many chunks to pull for context. */
    static final int DEFAULT_TOP_K = 8;

    private final VectorStore      vectorStore;      // null when vector.enabled=false
    private final EmbeddingClient  embeddingClient;  // null when vector.enabled=false
    private final DocumentRegistry documentRegistry;

    public RetrievalService(
            @Autowired(required = false) VectorStore     vectorStore,
            @Autowired(required = false) EmbeddingClient embeddingClient,
            DocumentRegistry documentRegistry) {
        this.vectorStore      = vectorStore;
        this.embeddingClient  = embeddingClient;
        this.documentRegistry = documentRegistry;
    }

    /**
     * Retrieves relevant context for a question, scoped to the given applicationId,
     * searching only the latest version of each document.
     *
     * @return a {@link RetrievalResult}; {@link RetrievalResult#hasContext()} is
     *         false when nothing relevant was found or retrieval is unavailable
     */
    public RetrievalResult retrieve(String applicationId, String question) {
        return retrieve(applicationId, question, false);
    }

    /**
     * As {@link #retrieve(String, String)}, optionally searching every version of each document.
     * A blank applicationId returns an empty result (this method is always scoped).
     */
    public RetrievalResult retrieve(String applicationId, String question, boolean includeAllVersions) {
        if (applicationId == null || applicationId.isBlank()) {
            return RetrievalResult.empty();
        }
        return search(applicationId, question, includeAllVersions);
    }

    /**
     * Retrieves relevant context for a question from EVERY indexed document, regardless
     * of which application it is filed under, searching only the latest version of each.
     */
    public RetrievalResult retrieveFromAll(String question) {
        return retrieveFromAll(question, false);
    }

    /** As {@link #retrieveFromAll(String)}, optionally searching every version of each document. */
    public RetrievalResult retrieveFromAll(String question, boolean includeAllVersions) {
        return search(null, question, includeAllVersions);
    }

    /** Shared search. {@code applicationId == null} means "do not filter by application". */
    private RetrievalResult search(String applicationId, String question, boolean includeAllVersions) {
        String scope = (applicationId == null ? "all documents" : "applicationId=" + applicationId)
                + (includeAllVersions ? " (all versions)" : " (latest versions)");

        if (vectorStore == null || embeddingClient == null || !vectorStore.isHealthy()) {
            log.info("Retrieval unavailable (vectorStore/embeddingClient absent or unhealthy) — "
                    + "answering without document context for {}", scope);
            return RetrievalResult.empty();
        }

        try {
            // Superseded versions are looked up in Postgres and excluded by document id, so no
            // Milvus schema change is needed and old versions stay available when asked for.
            Set<String> superseded = includeAllVersions
                    ? Set.of()
                    : documentRegistry.supersededDocumentIds(applicationId);

            List<Float> queryEmbedding = embeddingClient.embed(question);
            List<VectorDocument> hits =
                    vectorStore.search(queryEmbedding, DEFAULT_TOP_K, applicationId, superseded);

            if (hits.isEmpty()) {
                log.info("No document context found for {}", scope);
                return RetrievalResult.empty();
            }

            // Build a short, stable label per chunk (e.g. "remove-papular-dish.pdf#2") so the
            // LLM can cite exactly which excerpt it used, and we can later resolve that label
            // back to the real chunk text/metadata for a precise, non-hallucinated citation.
            List<RetrievedChunk> chunks = new ArrayList<>(hits.size());
            StringBuilder contextBuilder = new StringBuilder();
            boolean first = true;
            for (VectorDocument hit : hits) {
                String content = hit.content();
                if (content == null || content.isBlank()) {
                    continue;
                }
                String fileName = hit.metadata() != null ? hit.metadata().get("fileName") : null;
                String chunkIndex = hit.metadata() != null ? hit.metadata().get("chunkIndex") : null;
                String label = buildLabel(fileName, chunkIndex, chunks.size());

                chunks.add(new RetrievedChunk(label, fileName, chunkIndex, content, hit.score()));

                if (!first) {
                    contextBuilder.append("\n\n---\n\n");
                }
                first = false;
                contextBuilder.append('[').append(label).append("]\n").append(content);
            }

            log.info("Retrieved {} chunk(s) for {}", chunks.size(), scope);
            return new RetrievalResult(!chunks.isEmpty(), contextBuilder.toString(), chunks.size(), chunks);
        } catch (Exception e) {
            // Never fail the chat turn because retrieval hit a problem.
            log.warn("Retrieval failed for {} — {}", scope, e.getMessage());
            return RetrievalResult.empty();
        }
    }

    /**
     * Wraps a user question with retrieved context and grounding instructions, searching
     * only the latest version of each document.
     */
    public String buildGroundedMessage(String applicationId, String question) {
        return buildGroundedMessage(applicationId, question, false);
    }

    /**
     * Wraps a user question with retrieved context and grounding instructions.
     *
     * <ul>
     *   <li>applicationId given: context comes from that application's documents only.</li>
     *   <li>applicationId blank: context comes from all indexed documents. When nothing can
     *       be retrieved (vector store off/down/empty) the question is passed through unchanged.</li>
     * </ul>
     *
     * @param includeAllVersions when true, older versions of a document are searched as well
     */
    public String buildGroundedMessage(String applicationId, String question, boolean includeAllVersions) {
        // No applicationId → search every indexed document.
        if (applicationId == null || applicationId.isBlank()) {
            RetrievalResult all = retrieveFromAll(question, includeAllVersions);
            if (!all.hasContext()) {
                return question;
            }
            return """
                    The user is asking a question. Use the DOCUMENT CONTEXT below, which contains the
                    excerpts from the indexed documents that are most relevant to the question, to answer it.
                    Quote exact values (names, amounts, dates, IDs). If the context does not contain the
                    answer, say you could not find it in the indexed documents; do not invent it. If the
                    message is only a greeting or is unrelated to the documents, just reply normally.

                    === DOCUMENT CONTEXT (all indexed documents) ===
                    %s
                    === END CONTEXT ===

                    Question: %s
                    """.formatted(all.contextBlock(), question);
        }

        RetrievalResult result = retrieve(applicationId, question, includeAllVersions);
        if (!result.hasContext()) {
            // An applicationId WAS provided but no indexed content was found for it.
            // Be explicit so the agent doesn't confusingly ask the user to supply an
            // applicationId they already gave.
            return """
                    The user is asking about application "%s", but no indexed documents were
                    found for it. Do NOT ask the user to provide an applicationId or documentId —
                    they already provided "%s". Instead, tell them that no documents are currently
                    indexed for application "%s", and suggest they upload or ingest the document
                    for that application first.

                    Question: %s
                    """.formatted(applicationId, applicationId, applicationId, question);
        }
        return """
                You are answering a question about application "%s". Use ONLY the document
                context below to answer. If the answer is not contained in the context, say
                you don't have that information for this application.

                === DOCUMENT CONTEXT (application %s) ===
                %s
                === END CONTEXT ===

                Question: %s
                """.formatted(applicationId, applicationId, result.contextBlock(), question);
    }

    /** Builds a short, human-readable label identifying a chunk, e.g. "invoice.pdf#2". */
    private static String buildLabel(String fileName, String chunkIndex, int fallbackOrdinal) {
        if (fileName != null && !fileName.isBlank()) {
            return chunkIndex != null && !chunkIndex.isBlank()
                    ? fileName + "#" + chunkIndex
                    : fileName;
        }
        return "excerpt-" + fallbackOrdinal;
    }

    /** Outcome of a retrieval attempt. */
    public record RetrievalResult(boolean hasContext, String contextBlock, int chunkCount,
                                   List<RetrievedChunk> chunks) {
        public RetrievalResult(boolean hasContext, String contextBlock, int chunkCount) {
            this(hasContext, contextBlock, chunkCount, java.util.List.of());
        }

        public static RetrievalResult empty() {
            return new RetrievalResult(false, "", 0, java.util.List.of());
        }
    }

    /**
     * A single retrieved chunk with enough provenance to build a precise citation later:
     * the label cited in the prompt, its source file/chunk index, the exact chunk text
     * (so any snippet shown to the reviewer is copied verbatim, never paraphrased by the
     * LLM), and its similarity score.
     */
    public record RetrievedChunk(String label, String fileName, String chunkIndex,
                                  String content, Float score) { }
}
