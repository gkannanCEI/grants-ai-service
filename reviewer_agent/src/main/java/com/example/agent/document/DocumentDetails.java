package com.example.agent.document;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

import com.example.agent.exception.InvalidRequestException;
import com.example.agent.persistence.DocumentType;

/**
 * Validated, defaulted document details supplied with an upload.
 *
 * <p>Built once, up front, by {@link #resolve} so an invalid request is rejected
 * (HTTP 400) before any extraction, embedding or storage happens. Every ingest path
 * that does not receive details uses {@link #defaultsFor(String)}.
 *
 * <p>The three {@code ...} flags are stored only. Nothing in the ingestion pipeline
 * reads them yet.
 *
 * @param documentType                    never null; OTHER when not supplied
 * @param title                           never null or blank; file name without extension when not supplied
 * @param description                     null when not supplied or blank
 * @param extractKnowledgeObjects         stored only
 * @param buildOntology                   stored only
 * @param generateStructuredPolicyObjects stored only
 * @param generationRequestId             null when not supplied; groups the documents of one generation request
 * @param version                         null when not supplied (the next version is assigned automatically);
 *                                        otherwise the explicitly requested version, always at least 1
 */
public record DocumentDetails(
        DocumentType documentType,
        String       title,
        String       description,
        boolean      extractKnowledgeObjects,
        boolean      buildOntology,
        boolean      generateStructuredPolicyObjects,
        String       generationRequestId,
        Integer      version
) {

    public static final int MAX_TITLE_LENGTH               = 255;
    public static final int MAX_DESCRIPTION_LENGTH         = 2000;
    public static final int MAX_GENERATION_REQUEST_ID_LENGTH = 128;

    private static final String ALLOWED_TYPES = Arrays.stream(DocumentType.values())
            .map(Enum::name)
            .collect(Collectors.joining(", "));

    /** Details for paths that supply none: type OTHER, title from the file name, flags true. */
    public static DocumentDetails defaultsFor(String fileName) {
        return new DocumentDetails(DocumentType.OTHER, titleFromFileName(fileName),
                null, true, true, true, null, null);
    }

    /**
     * Validates and normalizes the raw upload parameters, without a generation request id
     * or an explicit version.
     */
    public static DocumentDetails resolve(String fileName,
                                          String rawDocumentType,
                                          String rawTitle,
                                          String rawDescription,
                                          boolean extractKnowledgeObjects,
                                          boolean buildOntology,
                                          boolean generateStructuredPolicyObjects) {
        return resolve(fileName, rawDocumentType, rawTitle, rawDescription,
                extractKnowledgeObjects, buildOntology, generateStructuredPolicyObjects, null, null);
    }

    /**
     * Validates and normalizes the raw upload parameters.
     *
     * @throws InvalidRequestException (HTTP 400) when the type is not allowed, the
     *         title/description/generationRequestId is too long, or the version is below 1.
     *         Over-long values are rejected, never truncated.
     */
    public static DocumentDetails resolve(String fileName,
                                          String rawDocumentType,
                                          String rawTitle,
                                          String rawDescription,
                                          boolean extractKnowledgeObjects,
                                          boolean buildOntology,
                                          boolean generateStructuredPolicyObjects,
                                          String rawGenerationRequestId,
                                          Integer rawVersion) {

        DocumentType type = parseType(rawDocumentType);

        String title = trimToNull(rawTitle);
        if (title != null && length(title) > MAX_TITLE_LENGTH) {
            throw new InvalidRequestException("title must be at most " + MAX_TITLE_LENGTH
                    + " characters (got " + length(title) + ")");
        }
        if (title == null) {
            title = titleFromFileName(fileName);
        }

        String description = trimToNull(rawDescription);
        if (description != null && length(description) > MAX_DESCRIPTION_LENGTH) {
            throw new InvalidRequestException("description must be at most " + MAX_DESCRIPTION_LENGTH
                    + " characters (got " + length(description) + ")");
        }

        String generationRequestId = trimToNull(rawGenerationRequestId);
        if (generationRequestId != null && length(generationRequestId) > MAX_GENERATION_REQUEST_ID_LENGTH) {
            throw new InvalidRequestException("generationRequestId must be at most "
                    + MAX_GENERATION_REQUEST_ID_LENGTH + " characters (got " + length(generationRequestId) + ")");
        }

        if (rawVersion != null && rawVersion < 1) {
            throw new InvalidRequestException("version must be 1 or greater (got " + rawVersion + ")");
        }

        return new DocumentDetails(type, title, description,
                extractKnowledgeObjects, buildOntology, generateStructuredPolicyObjects,
                generationRequestId, rawVersion);
    }

    /**
     * The file name without its extension ("plan.final.pdf" becomes "plan.final").
     * A leading dot is not treated as an extension (".gitignore" stays as is).
     * Cut to {@value #MAX_TITLE_LENGTH} characters because the column cannot hold more;
     * this is a derived default, not user input, so it is not rejected.
     */
    public static String titleFromFileName(String fileName) {
        String name = (fileName == null || fileName.isBlank()) ? "unknown" : fileName.trim();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        if (base.isBlank()) {
            base = name;
        }
        if (length(base) > MAX_TITLE_LENGTH) {
            base = base.substring(0, base.offsetByCodePoints(0, MAX_TITLE_LENGTH));
        }
        return base;
    }

    /** Trims a filter value from a query string; blank becomes null (no filter). */
    public static String normalizeFilter(String raw) {
        return trimToNull(raw);
    }

    private static DocumentType parseType(String raw) {
        String value = trimToNull(raw);
        if (value == null) {
            return DocumentType.OTHER;
        }
        try {
            return DocumentType.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            String shown = length(value) > 40 ? value.substring(0, value.offsetByCodePoints(0, 40)) + "..." : value;
            throw new InvalidRequestException("documentType '" + shown
                    + "' is not valid. Allowed values: " + ALLOWED_TYPES);
        }
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /** Length in characters (code points), which is how PostgreSQL counts VARCHAR(n). */
    private static int length(String s) {
        return s.codePointCount(0, s.length());
    }
}
