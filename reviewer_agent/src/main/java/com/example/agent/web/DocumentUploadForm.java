package com.example.agent.web;

import org.springframework.web.multipart.MultipartFile;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Documentation-only description of the multipart/form-data body of
 * {@code POST /api/documents/upload}.
 *
 * <p>Nothing binds to this type at runtime: the controller still reads each field with
 * {@code @RequestParam}. It exists so {@code /v3/api-docs} lists these as form fields
 * of the request body (what they are) instead of query-string parameters, which would
 * lead a generated client to put a long description in the URL and into access logs.
 */
@Schema(name = "DocumentUploadForm",
        description = "multipart/form-data fields for POST /api/documents/upload. Only 'file' is required.",
        requiredProperties = {"file"})
public record DocumentUploadForm(

        @Schema(description = "The document to extract and index (any format Tika reads).",
                type = "string", format = "binary")
        MultipartFile file,

        @Schema(description = "Grouping key the document is filed under (a reservationId or a CID for those uses).",
                example = "APP-001")
        String applicationId,

        @Schema(description = "Kind of document. Defaults to OTHER when omitted or blank.",
                allowableValues = {"BRD", "IMPLEMENTATION_PLAN", "POLICY_MANUAL", "REGULATION", "OTHER"},
                example = "POLICY_MANUAL")
        String documentType,

        @Schema(description = "Display title, max 255 characters. Defaults to the file name without "
                + "extension when blank or omitted. Longer values are rejected with 400.",
                maxLength = 255, example = "Grant eligibility policy")
        String title,

        @Schema(description = "Free-text description, max 2000 characters. Longer values are rejected with 400.",
                maxLength = 2000)
        String description,

        @Schema(description = "Stored only; does not change ingestion yet.", defaultValue = "true")
        Boolean extractKnowledgeObjects,

        @Schema(description = "Stored only; does not change ingestion yet.", defaultValue = "true")
        Boolean buildOntology,

        @Schema(description = "Stored only; does not change ingestion yet.", defaultValue = "true")
        Boolean generateStructuredPolicyObjects,

        @Schema(description = "Optional id that groups the documents belonging to one AI generation request "
                + "(for example a BRD and an Implementation Plan). Max 128 characters; returned by the list "
                + "endpoints, which can filter on it.",
                maxLength = 128, example = "GEN-2026-0042")
        String generationRequestId,

        @Schema(description = "Optional explicit version, 1 or greater. Two uploads with the same "
                + "applicationId, documentType and title (case-insensitive) are versions of one document. "
                + "When omitted, the next version number is assigned. A version that already exists is "
                + "rejected with 409.",
                minimum = "1", example = "2")
        Integer version
) { }
