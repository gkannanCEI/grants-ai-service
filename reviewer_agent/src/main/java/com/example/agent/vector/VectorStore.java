package com.example.agent.vector;

import java.util.Collection;
import java.util.List;

/**
 * Provider-agnostic interface for vector store operations.
 *
 * Current implementation: {@link MilvusVectorStore}
 * Add more by implementing this interface and switching via @Profile or @ConditionalOnProperty.
 */
public interface VectorStore {

    /**
     * Inserts or upserts a list of documents into the vector store.
     *
     * @param documents Documents with pre-computed embeddings to store
     */
    void upsert(List<VectorDocument> documents);

    /**
     * Searches for the top-k most similar documents to the given query embedding.
     *
     * @param queryEmbedding The embedding vector of the search query
     * @param topK           Maximum number of results to return
     * @return Ranked list of matching documents with similarity scores
     */
    List<VectorDocument> search(List<Float> queryEmbedding, int topK);

    /**
     * Searches for the top-k most similar documents, restricted to a single
     * applicationId. When {@code applicationId} is null or blank this behaves
     * like {@link #search(List, int)} (no filter).
     *
     * @param queryEmbedding The embedding vector of the search query
     * @param topK           Maximum number of results to return
     * @param applicationId  Restrict results to chunks stored under this application
     * @return Ranked list of matching documents with similarity scores
     */
    List<VectorDocument> search(List<Float> queryEmbedding, int topK, String applicationId);

    /**
     * Searches for the top-k most similar documents, optionally restricted to one application
     * and skipping the chunks of specific documents.
     *
     * @param queryEmbedding       The embedding vector of the search query
     * @param topK                 Maximum number of results to return
     * @param applicationId        Restrict results to this application; null or blank means all applications
     * @param excludedDocumentIds  Document IDs (the chunk {@code source}) whose chunks must NOT be
     *                             returned, e.g. superseded document versions; null or empty means none
     * @return Ranked list of matching documents with similarity scores
     */
    List<VectorDocument> search(List<Float> queryEmbedding, int topK, String applicationId,
                                Collection<String> excludedDocumentIds);

    /**
     * Deletes a document by its ID.
     *
     * @param id The document ID to delete
     */
    void delete(String id);

    /**
     * Deletes every chunk that belongs to one document (the chunk {@code source} is the
     * documentId). Deleting a document that has no chunks is not an error, so the call
     * can be repeated safely after a partial failure.
     *
     * @param documentId The document whose chunks are removed
     */
    void deleteByDocumentId(String documentId);

    /**
     * Returns true if the collection is ready and accessible.
     */
    boolean isHealthy();
}
