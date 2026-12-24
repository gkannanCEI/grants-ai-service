package com.example.agent.document;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import com.example.agent.exception.InvalidRequestException;
import com.example.agent.exception.VectorStoreException;
import com.example.agent.persistence.DocumentStatus;
import com.example.agent.persistence.IndexedDocument;
import com.example.agent.persistence.IndexedDocumentRepository;
import com.example.agent.vector.VectorStore;

/**
 * Deletes indexed documents: the chunks in the vector store first, then the metadata row.
 *
 * <p><b>Order matters.</b> Chunks are removed before the row. If the vector store fails, the row
 * is kept, so the document stays listed and the delete can simply be repeated. If the row delete
 * fails after the chunks are gone, repeating the delete is also safe, because removing a document
 * that has no chunks is not an error. The reverse order could leave searchable chunks that no
 * document row points to.
 *
 * <p>Before anything is deleted in a bulk request, the vector store must be reachable whenever
 * any selected document has chunks, so a Milvus outage fails the whole request up front
 * instead of deleting some documents and not others.
 *
 * <p>Only the Milvus-backed store is handled. In the in-memory mode
 * ({@code agent.vector.enabled=false}) there is no {@link VectorStore} bean and nothing here
 * removes the in-memory copies.
 */
@Service
public class DocumentDeletionService {

    private static final Logger log = LoggerFactory.getLogger(DocumentDeletionService.class);

    private final IndexedDocumentRepository repository;
    private final VectorStore               vectorStore;   // null when agent.vector.enabled=false

    public DocumentDeletionService(IndexedDocumentRepository repository,
                                   ObjectProvider<VectorStore> vectorStore) {
        this.repository  = repository;
        this.vectorStore = vectorStore.getIfAvailable();
    }

    /**
     * Deletes every document of one application, or only previews when {@code dryRun}.
     *
     * @throws InvalidRequestException (HTTP 400) when a selected document is still PROCESSING
     * @throws VectorStoreException    (HTTP 503) when chunks must be removed and the vector store is unavailable
     */
    public DocumentDeleteResult deleteApplication(String applicationId, boolean dryRun) {
        String appId = requireText(applicationId, "applicationId");
        List<IndexedDocument> documents = repository.findByApplicationIdOrderByCreatedAtDesc(appId);
        return process(appId, documents, dryRun);
    }

    /**
     * Deletes one document of the given application, or only previews when {@code dryRun}.
     *
     * @return empty when no such document exists under that application
     */
    public Optional<DocumentDeleteResult> deleteDocument(String applicationId, String documentId, boolean dryRun) {
        String appId = requireText(applicationId, "applicationId");
        String docId = requireText(documentId, "documentId");
        return repository.findById(docId)
                .filter(d -> appId.equals(d.getApplicationId()))
                .map(d -> process(appId, List.of(d), dryRun));
    }

    // ── internals ───────────────────────────────────────────────────────────

    private DocumentDeleteResult process(String applicationId, List<IndexedDocument> documents, boolean dryRun) {
        List<DocumentDeleteResult.Deleted> report = new ArrayList<>(documents.size());
        for (IndexedDocument d : documents) {
            report.add(describe(d));
        }

        if (dryRun || documents.isEmpty()) {
            return DocumentDeleteResult.of(applicationId, dryRun, report);
        }

        // Fail up front, before deleting anything.
        for (IndexedDocument d : documents) {
            if (d.getStatus() == DocumentStatus.PROCESSING) {
                throw new InvalidRequestException("Document " + d.getDocumentId()
                        + " is still PROCESSING. Wait for it to finish, then delete it.");
            }
        }
        boolean needsVectorStore = documents.stream().anyMatch(DocumentDeletionService::hasChunks);
        if (needsVectorStore && (vectorStore == null || !vectorStore.isHealthy())) {
            throw new VectorStoreException("Vector store unavailable. Nothing was deleted. "
                    + "Start Milvus and repeat the request.");
        }

        for (IndexedDocument d : documents) {
            if (hasChunks(d)) {
                vectorStore.deleteByDocumentId(d.getDocumentId());
            }
            repository.deleteById(d.getDocumentId());
            log.info("Deleted document id={} file={} applicationId={} chunks={}",
                    d.getDocumentId(), d.getFileName(), applicationId, d.getChunkCount());
        }
        return DocumentDeleteResult.of(applicationId, false, report);
    }

    /** FAILED and PENDING rows normally have no chunks; anything that was indexed does. */
    private static boolean hasChunks(IndexedDocument d) {
        return d.getStatus() == DocumentStatus.INDEXED || d.getChunkCount() > 0;
    }

    private static DocumentDeleteResult.Deleted describe(IndexedDocument d) {
        return new DocumentDeleteResult.Deleted(
                d.getDocumentId(),
                d.getFileName(),
                d.getDocumentType() == null ? null : d.getDocumentType().name(),
                d.getStatus() == null ? null : d.getStatus().name(),
                d.getChunkCount(),
                d.getVersion());
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new InvalidRequestException(name + " is required");
        }
        return value.trim();
    }
}
