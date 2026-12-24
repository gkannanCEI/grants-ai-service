package com.example.agent.document;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.ocr.TesseractOCRConfig;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.apache.tika.sax.BodyContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.example.agent.embedding.EmbeddingClient;
import com.example.agent.exception.ToolExecutionException;
import com.example.agent.exception.VectorStoreException;
import com.example.agent.vector.VectorDocument;
import com.example.agent.vector.VectorStore;

/**
 * Orchestrates the full document ingestion pipeline:
 *
 *   1. Extract text from any document format using Apache Tika
 *      (PDF, DOCX, XLSX, PPTX, ODT, HTML, TXT, RTF, images with OCR, etc.)
 *   2. Split into overlapping chunks via {@link DocumentChunker}
 *   3. Embed each chunk via {@link EmbeddingClient}
 *   4. Upsert all chunks into Milvus via {@link VectorStore}
 *
 * Returns an {@link IngestResult} with the generated documentId and statistics.
 * The documentId is what the agent uses in subsequent tool calls (readDocument,
 * scoreDocument, validateDocument).
 *
 * Only active when agent.vector.enabled=true (Milvus must be available).
 */
@Service
@ConditionalOnProperty(prefix = "agent.vector", name = "enabled", havingValue = "true", matchIfMissing = true)
public class DocumentIngestor {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestor.class);

    // Tika's BodyContentHandler limit — cap at 2 million chars (~4 MB of text)
    // to bound the parse footprint. Increase if you regularly process very large docs.
    private static final int TIKA_CHAR_LIMIT = 2_000_000;

    private final DocumentChunker  chunker;
    private final EmbeddingClient  embeddingClient;
    private final VectorStore      vectorStore;
    private final DocumentRegistry documentRegistry;
    private final int              expectedDimension;

    public DocumentIngestor(
            DocumentChunker  chunker,
            EmbeddingClient  embeddingClient,
            VectorStore      vectorStore,
            DocumentRegistry documentRegistry,
            com.example.agent.config.AgentProperties props
    ) {
        this.chunker           = chunker;
        this.embeddingClient   = embeddingClient;
        this.vectorStore       = vectorStore;
        this.documentRegistry  = documentRegistry;
        this.expectedDimension = props.resolveVectorDimension();
    }

    /**
     * Ingests a document uploaded as a {@link MultipartFile}.
     *
     * Supported formats: PDF, DOCX, XLSX, PPTX, ODP, ODT, HTML, TXT, RTF,
     * CSV, XML, JSON, images (requires Tesseract for OCR), and many more.
     *
     * @param file The uploaded file
     * @return IngestResult with documentId and ingestion statistics
     */
    public IngestResult ingest(MultipartFile file) {
        return ingest(file, null);
    }

    /**
     * Ingests a document, associating it with the given applicationId so it can
     * later be listed via the "documents for a session" endpoint.
     *
     * @param file          The uploaded file
     * @param applicationId Business application / session grouping key (null → default)
     * @return IngestResult with documentId and ingestion statistics
     */
    public IngestResult ingest(MultipartFile file, String applicationId) {
        return ingest(file, applicationId, DocumentDetails.defaultsFor(file.getOriginalFilename()));
    }

    /**
     * Same as {@link #ingest(MultipartFile, String)} but also records the supplied
     * document details on the metadata row. The details must already be validated
     * (see {@link DocumentDetails#resolve}); they do not affect extraction, chunking
     * or embedding, and nothing about them is written to Milvus.
     */
    public IngestResult ingest(MultipartFile file, String applicationId, DocumentDetails details) {
        String documentId = UUID.randomUUID().toString();
        String fileName   = file.getOriginalFilename() != null
                            ? file.getOriginalFilename() : "unknown";

        log.info("Ingesting document — id={} file={} size={}B",
                documentId, fileName, file.getSize());

        // 1. Extract text + metadata with Tika
        ExtractionResult extraction = extractWithTika(file, fileName);

        log.info("Extraction complete — id={} chars={} mimeType={}",
                documentId, extraction.text().length(), extraction.mimeType());

        // 2. Chunk the extracted text
        List<DocumentChunk> chunks = chunker.chunk(documentId, extraction.text());
        log.info("Chunked into {} chunks — documentId={}", chunks.size(), documentId);

        if (chunks.isEmpty()) {
            throw new ToolExecutionException("ingestDocument",
                    "No text could be extracted from: " + fileName);
        }

        String effectiveAppId = (applicationId != null && !applicationId.isBlank())
                ? applicationId : InMemoryDocumentStore.DEFAULT_APPLICATION_ID;

        // Partial-failure isolation: check the vector store is reachable BEFORE spending
        // time and embedding-API cost. If it's down, fail fast with a clearly retryable
        // signal — the text extraction above already succeeded, so a retry only needs to
        // re-run embedding + upsert, not re-extract.
        if (!vectorStore.isHealthy()) {
            throw new VectorStoreException(
                    "Vector store unavailable — document '" + fileName + "' was extracted and chunked ("
                    + chunks.size() + " chunks) but not stored. This is retryable: start Milvus and "
                    + "re-ingest, or set agent.vector.enabled=false to use the in-memory store.");
        }

        // 3. Embed all chunks in one batched call (one HTTP round-trip where the provider
        //    supports it), then validate dimensions before touching Milvus.
        List<String> chunkTexts = chunks.stream().map(DocumentChunk::text).toList();
        List<List<Float>> embeddings = embeddingClient.embedBatch(chunkTexts);

        if (embeddings.size() != chunks.size()) {
            throw new ToolExecutionException("ingestDocument",
                    "Embedding batch returned " + embeddings.size() + " vectors for "
                    + chunks.size() + " chunks — provider response was incomplete.");
        }

        List<VectorDocument> vectorDocs = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            DocumentChunk chunk    = chunks.get(i);
            List<Float>   embedding = embeddings.get(i);

            // Guard: a malformed/empty embedding or a dimension mismatch with the Milvus
            // collection is a common cause of huge gRPC buffer allocations (OOM) or silent
            // corruption. Fail fast with a clear message instead.
            int actualDim = (embedding == null) ? 0 : embedding.size();
            if (actualDim != expectedDimension) {
                throw new ToolExecutionException("ingestDocument",
                        "Embedding dimension mismatch for chunk " + chunk.chunkIndex()
                        + ": got " + actualDim + " floats but the Milvus collection expects "
                        + expectedDimension + ". Check agent.vector.dimension matches the "
                        + "embedding model output, and that the embedding API call succeeded.");
            }

            vectorDocs.add(VectorDocument.forInsert(
                    documentId + "_chunk_" + chunk.chunkIndex(),
                    chunk.text(),
                    embedding,
                    Map.of(
                            "source",        documentId,
                            "applicationId", effectiveAppId,
                            "fileName",      fileName,
                            "mimeType",      extraction.mimeType(),
                            "chunkIndex",    String.valueOf(chunk.chunkIndex()),
                            "charOffset",    String.valueOf(chunk.charOffset())
                    )
            ));
        }

        // 4. Store in Milvus. A failure here is retryable (extraction already done).
        try {
            vectorStore.upsert(vectorDocs);
        } catch (VectorStoreException e) {
            throw new VectorStoreException(
                    "Document '" + fileName + "' was extracted and embedded but the vector-store "
                    + "write failed (" + e.getMessage() + "). This is retryable — re-ingest once "
                    + "Milvus is healthy.", e);
        }

        log.info("Ingestion complete — documentId={} chunks={} stored in Milvus",
                documentId, vectorDocs.size());

        IngestResult result = new IngestResult(
                documentId,
                effectiveAppId,
                fileName,
                extraction.mimeType(),
                extraction.text().length(),
                chunks.size(),
                extraction.pageCount(),
                details.documentType(),
                details.title(),
                details.description(),
                details.extractKnowledgeObjects(),
                details.buildOntology(),
                details.generateStructuredPolicyObjects(),
                details.generationRequestId(),
                null                                   // version is assigned when the row is registered
        );
        try {
            return documentRegistry.register(result, details.version());
        } catch (RuntimeException e) {
            // The chunks are already in Milvus but the document was not recorded (for example a
            // version conflict that appeared after the early check). Remove them so no searchable
            // chunks exist for a document the registry does not know about.
            removeStoredChunks(vectorDocs);
            throw e;
        }
    }

    /** Best-effort removal of chunks that were just stored; stops at the first failure. */
    private void removeStoredChunks(List<VectorDocument> docs) {
        for (VectorDocument doc : docs) {
            try {
                vectorStore.delete(doc.id());
            } catch (Exception ex) {
                log.warn("Could not remove chunk {} after a failed registration ({}); "
                        + "remaining chunks of the document may be left in the vector store",
                        doc.id(), ex.getMessage());
                return;
            }
        }
    }

    // ── Private helpers ──────────────────────────────────────────────────────

    private ExtractionResult extractWithTika(MultipartFile file, String fileName) {
        AutoDetectParser parser  = new AutoDetectParser();
        Metadata         metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);

        BodyContentHandler handler = new BodyContentHandler(TIKA_CHAR_LIMIT);
        ParseContext context = buildTextOnlyContext(parser);

        try (InputStream stream = file.getInputStream()) {
            parser.parse(stream, handler, metadata, context);
        } catch (Exception e) {
            throw new ToolExecutionException("ingestDocument",
                    "Tika extraction failed for " + fileName + ": " + e.getMessage(), e);
        }

        String text     = handler.toString();
        String mimeType = metadata.get(Metadata.CONTENT_TYPE);
        if (mimeType == null) mimeType = "application/octet-stream";

        // Try to get page count from metadata (available for PDF, DOCX, etc.)
        int pageCount = -1;
        String pages  = metadata.get("xmpTPg:NPages");
        if (pages == null) pages = metadata.get("meta:page-count");
        if (pages != null) {
            try { pageCount = Integer.parseInt(pages.trim()); } catch (NumberFormatException ignored) {}
        }

        return new ExtractionResult(text, mimeType, pageCount);
    }

    /**
     * Builds a ParseContext tuned for text-only extraction — disables PDF page image rendering
     * and OCR so Tika does not rasterize pages into large in-memory image buffers (a common
     * cause of OutOfMemoryError even for tiny PDFs). Only the extracted text is needed here.
     */
    private ParseContext buildTextOnlyContext(Parser parser) {
        ParseContext context = new ParseContext();

        PDFParserConfig pdfConfig = new PDFParserConfig();
        pdfConfig.setExtractInlineImages(false);
        pdfConfig.setExtractUniqueInlineImagesOnly(true);
        pdfConfig.setOcrStrategy(PDFParserConfig.OCR_STRATEGY.NO_OCR);
        context.set(PDFParserConfig.class, pdfConfig);

        TesseractOCRConfig ocrConfig = new TesseractOCRConfig();
        ocrConfig.setSkipOcr(true);
        context.set(TesseractOCRConfig.class, ocrConfig);

        context.set(Parser.class, parser);
        return context;
    }

    /** Internal holder for Tika extraction output. */
    private record ExtractionResult(String text, String mimeType, int pageCount) {}
}
