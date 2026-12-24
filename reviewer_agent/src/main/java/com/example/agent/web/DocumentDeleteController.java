package com.example.agent.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.agent.document.DocumentDeleteResult;
import com.example.agent.document.DocumentDeletionService;
import com.example.agent.exception.InvalidRequestException;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Delete endpoints for indexed documents.
 *
 * <pre>
 *   DELETE /api/documents/{applicationId}?confirm=true               - delete every document of one application
 *   DELETE /api/documents/{applicationId}/{documentId}               - delete one document
 *   Add dryRun=true to either call to list what would be deleted without deleting it.
 * </pre>
 *
 * Deleting removes the Milvus chunks and the {@code indexed_document} row. Original files are
 * not kept by this service, so a deleted document can only be restored by uploading it again.
 */
@RestController
@RequestMapping("/api")
@Tag(name = "Document deletion", description = "Remove indexed documents (Milvus chunks and metadata row)")
public class DocumentDeleteController {

    private static final Logger log = LoggerFactory.getLogger(DocumentDeleteController.class);

    private final DocumentDeletionService deletionService;

    public DocumentDeleteController(DocumentDeletionService deletionService) {
        this.deletionService = deletionService;
    }

    @Operation(
            summary = "Delete all documents of one application",
            description = """
                    Removes every document tracked under the applicationId: first its chunks in
                    Milvus, then its metadata row. Requires confirm=true, because this removes
                    all of the application's documents at once. Use dryRun=true to see what
                    would be deleted. If any document has chunks and Milvus is unreachable,
                    nothing is deleted (HTTP 503).""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Deleted (or previewed when dryRun=true)",
                    content = @Content(schema = @Schema(implementation = DocumentDeleteResult.class))),
            @ApiResponse(responseCode = "400", description = "confirm=true missing, or a document is still PROCESSING",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "Milvus unavailable; nothing was deleted",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @DeleteMapping("/documents/{applicationId}")
    public ResponseEntity<DocumentDeleteResult> deleteApplication(
            @PathVariable String applicationId,
            @Parameter(description = "Must be true to delete (not needed with dryRun=true)")
            @RequestParam(defaultValue = "false") boolean confirm,
            @Parameter(description = "true = only list what would be deleted")
            @RequestParam(defaultValue = "false") boolean dryRun) {

        if (!dryRun && !confirm) {
            throw new InvalidRequestException(
                    "Deleting all documents of an application requires confirm=true "
                    + "(or use dryRun=true to preview).");
        }
        DocumentDeleteResult result = deletionService.deleteApplication(applicationId, dryRun);
        log.info("DELETE /api/documents/{} dryRun={} - {} document(s), {} chunk(s)",
                applicationId, dryRun, result.documentCount(), result.chunkCount());
        return ResponseEntity.ok(result);
    }

    @Operation(
            summary = "Delete one document",
            description = """
                    Removes one document's chunks from Milvus, then its metadata row.
                    Returns 404 when the document does not exist under that applicationId.
                    Use dryRun=true to preview.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Deleted (or previewed when dryRun=true)",
                    content = @Content(schema = @Schema(implementation = DocumentDeleteResult.class))),
            @ApiResponse(responseCode = "404", description = "No such document under that applicationId",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "Milvus unavailable; nothing was deleted",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @DeleteMapping("/documents/{applicationId}/{documentId}")
    public ResponseEntity<?> deleteDocument(
            @PathVariable String applicationId,
            @PathVariable String documentId,
            @RequestParam(defaultValue = "false") boolean dryRun,
            HttpServletRequest request) {

        return deletionService.deleteDocument(applicationId, documentId, dryRun)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(404).body(ErrorResponse.of(
                        404, "Not Found",
                        "No document " + documentId + " under applicationId " + applicationId,
                        request.getRequestURI())));
    }
}
