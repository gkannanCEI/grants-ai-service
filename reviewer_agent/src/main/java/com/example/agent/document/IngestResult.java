package com.example.agent.document;

import com.example.agent.persistence.DocumentType;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Result returned after a document is ingested.
 *
 * @param documentId    Generated UUID for the document — use this in follow-up agent calls
 * @param applicationId Business application ID associated with the document
 * @param fileName      Original uploaded file name
 * @param mimeType      Detected MIME type (e.g. application/pdf, text/plain)
 * @param charCount     Total characters extracted
 * @param chunkCount    Number of chunks stored
 * @param pageCount     Number of pages (if detectable, else -1)
 * @param documentType  Kind of document (OTHER when the caller did not say)
 * @param title         Display title (file name without extension when not supplied)
 * @param description   Free-text description, or null
 * @param extractKnowledgeObjects         Stored option flag (no effect on ingestion yet)
 * @param buildOntology                   Stored option flag (no effect on ingestion yet)
 * @param generateStructuredPolicyObjects Stored option flag (no effect on ingestion yet)
 */
public record IngestResult(
        String documentId,
        String applicationId,
        String fileName,
        String mimeType,
        int    charCount,
        int    chunkCount,
        int    pageCount,

        @Schema(description = "Kind of document. OTHER when not supplied at upload.",
                example = "POLICY_MANUAL")
        DocumentType documentType,

        @Schema(description = "Display title. The file name without extension when not supplied at upload.",
                example = "Grant policy manual", maxLength = 255)
        String title,

        @Schema(description = "Free-text description, or null when not supplied.",
                nullable = true, maxLength = 2000)
        String description,

        @Schema(description = "Stored option flag; does not change ingestion yet.", example = "true")
        boolean extractKnowledgeObjects,

        @Schema(description = "Stored option flag; does not change ingestion yet.", example = "true")
        boolean buildOntology,

        @Schema(description = "Stored option flag; does not change ingestion yet.", example = "true")
        boolean generateStructuredPolicyObjects,

        @Schema(description = "Id grouping the documents of one generation request, or null when not supplied.",
                nullable = true, maxLength = 128, example = "GEN-2026-0042")
        String generationRequestId,

        @Schema(description = "Version of this document. Two uploads with the same applicationId, documentType "
                + "and title (case-insensitive) are versions of the same document. Assigned automatically "
                + "(next number) unless the caller sent one.",
                minimum = "1", example = "2")
        Integer version
) {
    /** A copy of this result carrying the version that was actually assigned when it was registered. */
    public IngestResult withVersion(Integer assigned) {
        return new IngestResult(documentId, applicationId, fileName, mimeType, charCount, chunkCount, pageCount,
                documentType, title, description, extractKnowledgeObjects, buildOntology,
                generateStructuredPolicyObjects, generationRequestId, assigned);
    }
}
