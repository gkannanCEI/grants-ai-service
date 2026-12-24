package com.example.agent.document;

import java.time.Instant;

import com.example.agent.persistence.DocumentType;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Lightweight, metadata-only view of a tracked document.
 *
 * Returned by the "list documents for a session" endpoint. Deliberately
 * excludes the full extracted text — callers use {@code documentId} with
 * the read endpoints/tools to retrieve content.
 *
 * @param documentId    UUID assigned at upload time
 * @param applicationId Business application / session grouping key
 * @param fileName      Original uploaded file name
 * @param mimeType      Detected MIME type (e.g. application/pdf)
 * @param charCount     Total characters extracted
 * @param chunkCount    Number of chunks stored (1 for the in-memory path)
 * @param pageCount     Page count if detectable, else -1
 * @param status        Processing status: PENDING / PROCESSING / INDEXED / FAILED
 * @param indexedAt     When the document was indexed (or created, if not yet indexed)
 * @param documentType  Kind of document (OTHER when none was supplied)
 * @param title         Display title (never null; falls back to the file name)
 * @param description   Free-text description, or null
 * @param extractKnowledgeObjects         Stored option flag (no effect on ingestion yet)
 * @param buildOntology                   Stored option flag (no effect on ingestion yet)
 * @param generateStructuredPolicyObjects Stored option flag (no effect on ingestion yet)
 */
public record DocumentSummary(
        String  documentId,
        String  applicationId,
        String  fileName,
        String  mimeType,
        int     charCount,
        int     chunkCount,
        int     pageCount,
        String  status,
        Instant indexedAt,

        @Schema(description = "Kind of document. OTHER when none was supplied at upload.",
                example = "POLICY_MANUAL")
        DocumentType documentType,

        @Schema(description = "Display title. Never null; falls back to the file name.",
                example = "Grant policy manual", maxLength = 255)
        String  title,

        @Schema(description = "Free-text description, or null when none was supplied.",
                nullable = true, maxLength = 2000)
        String  description,

        @Schema(description = "Stored option flag; does not change ingestion yet.", example = "true")
        boolean extractKnowledgeObjects,

        @Schema(description = "Stored option flag; does not change ingestion yet.", example = "true")
        boolean buildOntology,

        @Schema(description = "Stored option flag; does not change ingestion yet.", example = "true")
        boolean generateStructuredPolicyObjects,

        @Schema(description = "Id grouping the documents of one generation request, or null when not supplied.",
                nullable = true, maxLength = 128, example = "GEN-2026-0042")
        String  generationRequestId,

        @Schema(description = "Version within the document (same applicationId + documentType + title, "
                + "case-insensitive). Null for documents that are not INDEXED.",
                nullable = true, minimum = "1", example = "2")
        Integer version,

        @Schema(description = "True when this is the newest INDEXED version of its document, which is the "
                + "version chat and question answering search by default. False for older versions and "
                + "for documents that are not INDEXED.", example = "true")
        boolean latest
) {}
