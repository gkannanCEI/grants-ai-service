package com.example.agent.persistence;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for {@link IndexedDocument}.
 */
@Repository
public interface IndexedDocumentRepository extends JpaRepository<IndexedDocument, String> {

    /** All documents filed under an applicationId, newest first. */
    List<IndexedDocument> findByApplicationIdOrderByCreatedAtDesc(String applicationId);

    /** Documents of one application that belong to one generation request, newest first. */
    List<IndexedDocument> findByApplicationIdAndGenerationRequestIdOrderByCreatedAtDesc(
            String applicationId, String generationRequestId);

    /** Documents that belong to one generation request, across applications, newest first. */
    List<IndexedDocument> findByGenerationRequestIdOrderByCreatedAtDesc(String generationRequestId);

    /** Every document with the given status, newest first. */
    List<IndexedDocument> findByStatusOrderByCreatedAtDesc(DocumentStatus status);

    /** Most recent documents across all applications, newest first (capped at 200). */
    List<IndexedDocument> findTop200ByOrderByCreatedAtDesc();

    /** Lookup by the source endpoint URL (used for de-duplication). */
    List<IndexedDocument> findBySourceUrl(String sourceUrl);

    /** True if a successfully indexed record already exists for this source URL + content hash. */
    boolean existsBySourceUrlAndContentHashAndStatus(String sourceUrl, String contentHash, DocumentStatus status);

    /**
     * True if a successfully indexed record already exists for this application +
     * source + content hash. De-dup is scoped per application, so the same file
     * ingested under a different applicationId is treated as new.
     */
    boolean existsByApplicationIdAndSourceUrlAndContentHashAndStatus(
            String applicationId, String sourceUrl, String contentHash, DocumentStatus status);

    Optional<IndexedDocument> findFirstBySourceUrlAndContentHash(String sourceUrl, String contentHash);

    // ── Versioning: the document key is applicationId + documentType + lower(title) ──

    /** Highest version among INDEXED documents with this key, or null when there is none. */
    @Query("""
            SELECT MAX(d.version) FROM IndexedDocument d
             WHERE d.status = :status
               AND d.applicationId = :applicationId
               AND d.documentType = :documentType
               AND LOWER(d.title) = LOWER(:title)""")
    Integer findMaxVersion(@Param("status") DocumentStatus status,
                           @Param("applicationId") String applicationId,
                           @Param("documentType") DocumentType documentType,
                           @Param("title") String title);

    /** Number of INDEXED documents with this key and exactly this version (0 or 1). */
    @Query("""
            SELECT COUNT(d) FROM IndexedDocument d
             WHERE d.status = :status
               AND d.applicationId = :applicationId
               AND d.documentType = :documentType
               AND LOWER(d.title) = LOWER(:title)
               AND d.version = :version""")
    long countVersion(@Param("status") DocumentStatus status,
                      @Param("applicationId") String applicationId,
                      @Param("documentType") DocumentType documentType,
                      @Param("title") String title,
                      @Param("version") int version);

    /**
     * IDs of INDEXED documents that have been superseded: another INDEXED document with
     * the same key has a higher version. These are excluded from latest-only retrieval.
     */
    @Query("""
            SELECT d.documentId FROM IndexedDocument d
             WHERE d.status = :status
               AND d.version < (
                    SELECT MAX(x.version) FROM IndexedDocument x
                     WHERE x.status = :status
                       AND x.applicationId = d.applicationId
                       AND x.documentType = d.documentType
                       AND LOWER(x.title) = LOWER(d.title))""")
    List<String> findSupersededDocumentIds(@Param("status") DocumentStatus status);

    /** Same as {@link #findSupersededDocumentIds} but limited to one application. */
    @Query("""
            SELECT d.documentId FROM IndexedDocument d
             WHERE d.status = :status
               AND d.applicationId = :applicationId
               AND d.version < (
                    SELECT MAX(x.version) FROM IndexedDocument x
                     WHERE x.status = :status
                       AND x.applicationId = d.applicationId
                       AND x.documentType = d.documentType
                       AND LOWER(x.title) = LOWER(d.title))""")
    List<String> findSupersededDocumentIdsByApplicationId(@Param("status") DocumentStatus status,
                                                          @Param("applicationId") String applicationId);
}
