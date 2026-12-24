package com.example.agent.document;

import java.util.List;

/**
 * Outcome of deleting (or previewing the deletion of) documents.
 *
 * @param applicationId the application the documents belong to
 * @param dryRun        true when nothing was deleted and this only lists what would be
 * @param documents     the documents deleted, or that would be deleted when {@code dryRun}
 */
public record DocumentDeleteResult(
        String         applicationId,
        boolean        dryRun,
        int            documentCount,
        int            chunkCount,
        List<Deleted>  documents
) {

    /** One document that was (or would be) removed. */
    public record Deleted(
            String documentId,
            String fileName,
            String documentType,
            String status,
            int    chunkCount,
            Integer version
    ) {}

    public static DocumentDeleteResult of(String applicationId, boolean dryRun, List<Deleted> documents) {
        int chunks = documents.stream().mapToInt(Deleted::chunkCount).sum();
        return new DocumentDeleteResult(applicationId, dryRun, documents.size(), chunks, List.copyOf(documents));
    }
}
