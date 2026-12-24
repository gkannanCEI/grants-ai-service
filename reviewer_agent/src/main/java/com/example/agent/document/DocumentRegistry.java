package com.example.agent.document;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.example.agent.exception.VersionConflictException;
import com.example.agent.persistence.DocumentStatus;
import com.example.agent.persistence.DocumentType;
import com.example.agent.persistence.IndexedDocument;
import com.example.agent.persistence.IndexedDocumentRepository;

import jakarta.persistence.EntityManager;

/**
 * Postgres-backed registry of documents known to the system, grouped by
 * {@code applicationId} (the effective per-session key used at upload time).
 *
 * <p>This is the source of truth for:
 * <ul>
 *   <li>the {@code GET /api/documents/{applicationId}} listing (including status)</li>
 *   <li>startup de-duplication of the configured source endpoint</li>
 *   <li>document versions: which uploads are versions of the same document, and which
 *       of them is the latest (used to keep old versions out of retrieval)</li>
 * </ul>
 *
 * <p>Both ingestion paths record here at ingest time
 * ({@link SimpleDocumentIngestor}, {@link DocumentIngestor}). Vector data lives
 * in Milvus; this registry only persists metadata and processing status so it
 * survives restarts.
 *
 * <p><b>Versions.</b> Two uploads are versions of the same document when they have the same
 * applicationId, documentType and title (title compared case-insensitively). Only INDEXED
 * documents carry a version, so failed attempts never use up a version number.
 */
@Component
public class DocumentRegistry {

    private static final Logger log = LoggerFactory.getLogger(DocumentRegistry.class);

    /** The list endpoint over all applications returns at most this many rows. */
    static final int LIST_ALL_LIMIT = 200;

    private final IndexedDocumentRepository repository;
    private final EntityManager             entityManager;

    public DocumentRegistry(IndexedDocumentRepository repository, EntityManager entityManager) {
        this.repository    = repository;
        this.entityManager = entityManager;
    }

    // ── Registration ─────────────────────────────────────────────────────────

    /**
     * Records a freshly indexed document (from an upload) with status INDEXED and the next
     * version of its document. Idempotent on documentId.
     *
     * @return the result carrying the version that was assigned
     */
    @Transactional
    public IngestResult register(IngestResult result) {
        return register(result, null, null, null);
    }

    /**
     * As {@link #register(IngestResult)}, but with a version requested by the caller.
     *
     * @param requestedVersion explicit version, or null for "the next one"
     * @throws VersionConflictException when that version already exists for the document
     */
    @Transactional
    public IngestResult register(IngestResult result, Integer requestedVersion) {
        return register(result, null, null, requestedVersion);
    }

    /**
     * Records a freshly indexed document, optionally capturing the source URL and
     * content hash (used when the document came from the configured source endpoint).
     * A document that is already INDEXED keeps its version.
     */
    @Transactional
    public IngestResult register(IngestResult result, String sourceUrl, String contentHash) {
        return register(result, sourceUrl, contentHash, null);
    }

    @Transactional
    public IngestResult register(IngestResult result, String sourceUrl, String contentHash,
                                 Integer requestedVersion) {
        String appId = normalize(result.applicationId());

        IndexedDocument entity = repository.findById(result.documentId())
                .orElseGet(() -> new IndexedDocument(
                        result.documentId(), appId, sourceUrl,
                        result.fileName(), result.mimeType(), contentHash,
                        DocumentStatus.PENDING));

        entity.setApplicationId(appId);
        if (sourceUrl   != null) entity.setSourceUrl(sourceUrl);
        if (contentHash != null) entity.setContentHash(contentHash);
        entity.setFileName(result.fileName());
        // Document details travel on the IngestResult so they are written in this same row/transaction.
        entity.setDocumentType(result.documentType());
        entity.setTitle(result.title());
        entity.setDescription(result.description());
        entity.setExtractKnowledgeObjects(result.extractKnowledgeObjects());
        entity.setBuildOntology(result.buildOntology());
        entity.setGenerateStructuredPolicyObjects(result.generateStructuredPolicyObjects());
        if (result.generationRequestId() != null) {
            entity.setGenerationRequestId(result.generationRequestId());
        }

        // A document that already has a version (the source indexer registers twice) keeps it.
        if (entity.getVersion() == null || entity.getStatus() != DocumentStatus.INDEXED) {
            entity.setVersion(assignVersion(entity, requestedVersion));
        }

        entity.markIndexed(result.mimeType(), result.charCount(),
                result.chunkCount(), result.pageCount());

        repository.save(entity);
        log.info("Registered indexed document — id={} applicationId={} fileName={} version={} status=INDEXED",
                entity.getDocumentId(), appId, entity.getFileName(), entity.getVersion());
        return result.withVersion(entity.getVersion());
    }

    /**
     * Fails fast, BEFORE any extraction or embedding, when the caller asked for a version
     * that already exists for the same document.
     *
     * @param applicationId the application the document will be filed under (null/blank = default)
     * @param details       the validated upload details; nothing happens when no version was requested
     * @throws VersionConflictException when the requested version already exists
     */
    @Transactional(readOnly = true)
    public void assertVersionAvailable(String applicationId, DocumentDetails details) {
        if (details.version() == null) {
            return;
        }
        String appId = normalize(applicationId);
        if (repository.countVersion(DocumentStatus.INDEXED, appId, details.documentType(),
                details.title(), details.version()) > 0) {
            throw conflict(appId, details.documentType(), details.title(), details.version());
        }
    }

    // ── Listing ──────────────────────────────────────────────────────────────

    /**
     * Lists all documents filed under the given applicationId as metadata-only
     * summaries, newest first. Returns an empty list if none exist.
     */
    @Transactional(readOnly = true)
    public List<DocumentSummary> listByApplicationId(String applicationId) {
        return listByApplicationId(applicationId, null, false);
    }

    /**
     * Lists the documents filed under an application, newest first.
     *
     * @param generationRequestId when not null, only documents that belong to that generation request
     * @param latestOnly          when true, only the newest INDEXED version of each document
     */
    @Transactional(readOnly = true)
    public List<DocumentSummary> listByApplicationId(String applicationId, String generationRequestId,
                                                     boolean latestOnly) {
        String appId = normalize(applicationId);
        String grid  = DocumentDetails.normalizeFilter(generationRequestId);

        List<IndexedDocument> rows = grid == null
                ? repository.findByApplicationIdOrderByCreatedAtDesc(appId)
                : repository.findByApplicationIdAndGenerationRequestIdOrderByCreatedAtDesc(appId, grid);

        return summarize(rows, supersededDocumentIds(appId), latestOnly, Integer.MAX_VALUE);
    }

    /**
     * Lists the most recent documents across all applications (newest first,
     * capped at 200) as metadata-only summaries.
     */
    @Transactional(readOnly = true)
    public List<DocumentSummary> listAll() {
        return listAll(null, false);
    }

    /**
     * Lists the most recent documents across all applications, newest first, capped at 200
     * (the cap is applied after the filters).
     *
     * @param generationRequestId when not null, only documents that belong to that generation request
     * @param latestOnly          when true, only the newest INDEXED version of each document
     */
    @Transactional(readOnly = true)
    public List<DocumentSummary> listAll(String generationRequestId, boolean latestOnly) {
        String grid = DocumentDetails.normalizeFilter(generationRequestId);

        List<IndexedDocument> rows;
        if (grid != null) {
            rows = repository.findByGenerationRequestIdOrderByCreatedAtDesc(grid);
        } else if (latestOnly) {
            // INDEXED rows only: older and failed rows are filtered out anyway, and the cap
            // must apply to what is left, not to the unfiltered newest 200.
            rows = repository.findByStatusOrderByCreatedAtDesc(DocumentStatus.INDEXED);
        } else {
            rows = repository.findTop200ByOrderByCreatedAtDesc();
        }
        return summarize(rows, supersededDocumentIds(null), latestOnly, LIST_ALL_LIMIT);
    }

    // ── Versions ─────────────────────────────────────────────────────────────

    /**
     * IDs of INDEXED documents that a newer INDEXED version has replaced. Retrieval skips
     * their chunks by default so the old and new text of the same document are never both searched.
     * The old versions stay in the database and in Milvus; they can still be searched on request.
     *
     * @param applicationId when null or blank, every application; otherwise just that one
     */
    @Transactional(readOnly = true)
    public Set<String> supersededDocumentIds(String applicationId) {
        List<String> ids = (applicationId == null || applicationId.isBlank())
                ? repository.findSupersededDocumentIds(DocumentStatus.INDEXED)
                : repository.findSupersededDocumentIdsByApplicationId(DocumentStatus.INDEXED, applicationId);
        return new HashSet<>(ids);
    }

    /**
     * Picks the version for a document that is being indexed. Takes a transaction-scoped
     * lock on the document key first, so two simultaneous uploads of the same document
     * cannot both read the same "highest version" and end up with the same number.
     */
    private Integer assignVersion(IndexedDocument entity, Integer requestedVersion) {
        String appId = entity.getApplicationId();
        DocumentType type = entity.getDocumentType();
        String title = entity.getTitle();

        lockDocumentKey(appId, type, title);

        if (requestedVersion != null) {
            if (repository.countVersion(DocumentStatus.INDEXED, appId, type, title, requestedVersion) > 0) {
                throw conflict(appId, type, title, requestedVersion);
            }
            return requestedVersion;
        }
        Integer max = repository.findMaxVersion(DocumentStatus.INDEXED, appId, type, title);
        return max == null ? 1 : max + 1;
    }

    private void lockDocumentKey(String applicationId, DocumentType type, String title) {
        // '\u001f' (unit separator) joins the parts; PostgreSQL text cannot contain a NUL character.
        String key = applicationId + '\u001f' + type.name() + '\u001f' + title.toLowerCase(Locale.ROOT);
        entityManager.createNativeQuery("SELECT 1 FROM pg_advisory_xact_lock(hashtext(:key))")
                .setParameter("key", key)
                .getResultList();
    }

    private static VersionConflictException conflict(String appId, DocumentType type, String title, int version) {
        return new VersionConflictException("Version " + version + " already exists for this document "
                + "(applicationId=" + appId + ", documentType=" + type.name() + ", title='" + title + "'). "
                + "Omit 'version' to have the next number assigned automatically.");
    }

    // ── De-duplication / status helpers (used by the source indexer) ─────────

    /**
     * True if this source + content hash has already been successfully indexed
     * FOR THE GIVEN applicationId. De-dup is per application, so the same file
     * ingested under a different applicationId is treated as new.
     */
    @Transactional(readOnly = true)
    public boolean isAlreadyIndexed(String applicationId, String sourceUrl, String contentHash) {
        return repository.existsByApplicationIdAndSourceUrlAndContentHashAndStatus(
                normalize(applicationId), sourceUrl, contentHash, DocumentStatus.INDEXED);
    }

    @Transactional(readOnly = true)
    public Optional<IndexedDocument> findBySource(String sourceUrl, String contentHash) {
        return repository.findFirstBySourceUrlAndContentHash(sourceUrl, contentHash);
    }

    /** Records a FAILED attempt so failures are visible and re-tryable. */
    @Transactional
    public void recordFailure(String documentId, String applicationId, String sourceUrl,
                              String fileName, String contentHash, String errorMessage) {
        IndexedDocument entity = repository.findById(documentId)
                .orElseGet(() -> new IndexedDocument(
                        documentId, normalize(applicationId), sourceUrl,
                        fileName, null, contentHash, DocumentStatus.PENDING));
        if (entity.getTitle() == null) {
            entity.setTitle(DocumentDetails.titleFromFileName(fileName));
        }
        entity.markFailed(errorMessage);
        repository.save(entity);
        log.warn("Recorded FAILED document — id={} sourceUrl={} reason={}",
                documentId, sourceUrl, errorMessage);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static List<DocumentSummary> summarize(List<IndexedDocument> rows, Set<String> superseded,
                                                   boolean latestOnly, int limit) {
        return rows.stream()
                .filter(d -> !latestOnly || isLatest(d, superseded))
                .limit(limit)
                .map(d -> toSummary(d, isLatest(d, superseded)))
                .toList();
    }

    /** The newest INDEXED version of its document. */
    private static boolean isLatest(IndexedDocument d, Set<String> superseded) {
        return d.getStatus() == DocumentStatus.INDEXED && !superseded.contains(d.getDocumentId());
    }

    private static DocumentSummary toSummary(IndexedDocument d, boolean latest) {
        return new DocumentSummary(
                d.getDocumentId(),
                d.getApplicationId(),
                d.getFileName(),
                d.getMimeType(),
                d.getCharCount(),
                d.getChunkCount(),
                d.getPageCount(),
                d.getStatus().name(),
                d.getIndexedAt() != null ? d.getIndexedAt() : d.getCreatedAt(),
                d.getDocumentType(),
                d.getTitle() != null ? d.getTitle() : DocumentDetails.titleFromFileName(d.getFileName()),
                d.getDescription(),
                d.isExtractKnowledgeObjects(),
                d.isBuildOntology(),
                d.isGenerateStructuredPolicyObjects(),
                d.getGenerationRequestId(),
                d.getVersion(),
                latest
        );
    }

    private static String normalize(String applicationId) {
        return (applicationId != null && !applicationId.isBlank())
                ? applicationId
                : InMemoryDocumentStore.DEFAULT_APPLICATION_ID;
    }
}
