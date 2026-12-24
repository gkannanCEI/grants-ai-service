package com.example.agent.document;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits extracted document text into overlapping, token-aware chunks for embedding.
 *
 * Strategy: recursive splitting on progressively finer structural boundaries
 * (paragraphs → sentences → words), packing pieces into chunks that stay under
 * a target token budget, with a token-based overlap carried between chunks so
 * context is preserved across boundaries.
 *
 * Why token-aware: embedding models have token limits, not character limits.
 * We approximate tokens as ~4 characters/token (a well-established rule of thumb
 * for English text) so chunk sizes line up with model budgets without pulling in
 * a heavyweight tokenizer dependency.
 *
 * Default config:
 *   maxTokens     = 512 tokens  (~2048 characters)
 *   overlapTokens = 76  tokens  (~15% overlap)
 */
@Component
public class DocumentChunker {

    /** Rough chars-per-token ratio for English prose. */
    private static final int CHARS_PER_TOKEN = 4;

    private static final int DEFAULT_MAX_TOKENS     = 512;
    private static final int DEFAULT_OVERLAP_TOKENS = 76;

    private final int maxChars;
    private final int overlapChars;

    public DocumentChunker() {
        this(DEFAULT_MAX_TOKENS, DEFAULT_OVERLAP_TOKENS);
    }

    public DocumentChunker(int maxTokens, int overlapTokens) {
        this.maxChars     = maxTokens * CHARS_PER_TOKEN;
        this.overlapChars = Math.min(overlapTokens, maxTokens / 2) * CHARS_PER_TOKEN;
    }

    /**
     * Splits the given text into overlapping, token-budgeted chunks.
     *
     * @param documentId The parent document ID (stored as metadata on each chunk)
     * @param text       The full extracted document text
     * @return Ordered list of chunks ready for embedding
     */
    public List<DocumentChunk> chunk(String documentId, String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }

        // Normalize whitespace — collapse excessive blank lines and trailing spaces.
        String normalized = text
                .replace("\r\n", "\n")
                .replaceAll("[ \t]+", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();

        // 1. Recursively break the text into atomic pieces that each fit the budget.
        List<String> pieces = splitRecursively(normalized, maxChars);

        // 2. Pack pieces into chunks up to maxChars, carrying a token-based overlap.
        return packWithOverlap(documentId, pieces, normalized);
    }

    /**
     * Recursively splits text on progressively finer separators until every piece
     * fits within {@code limit} characters. Separators are tried in order:
     * paragraph breaks → sentence breaks → line breaks → words → hard character cut.
     */
    private List<String> splitRecursively(String text, int limit) {
        List<String> result = new ArrayList<>();
        if (text.length() <= limit) {
            if (!text.isBlank()) result.add(text);
            return result;
        }

        String[] separators = {"\n\n", ". ", "\n", " "};
        for (String sep : separators) {
            if (!text.contains(sep)) continue;

            String[] parts = text.split(java.util.regex.Pattern.quote(sep), -1);
            if (parts.length < 2) continue;

            StringBuilder current = new StringBuilder();
            for (String part : parts) {
                String candidate = current.length() == 0 ? part : current + sep + part;
                if (candidate.length() <= limit) {
                    current.setLength(0);
                    current.append(candidate);
                } else {
                    if (current.length() > 0) {
                        result.addAll(splitRecursively(current.toString(), limit));
                    }
                    current.setLength(0);
                    current.append(part);
                }
            }
            if (current.length() > 0) {
                result.addAll(splitRecursively(current.toString(), limit));
            }
            return result;
        }

        // No separator helped — hard-cut on character boundaries as a last resort.
        for (int i = 0; i < text.length(); i += limit) {
            result.add(text.substring(i, Math.min(i + limit, text.length())));
        }
        return result;
    }

    /**
     * Packs atomic pieces into chunks up to {@code maxChars}, carrying the trailing
     * {@code overlapChars} of each emitted chunk into the start of the next one so
     * context is not lost at boundaries. charOffset is resolved against the
     * normalized text so chunks remain locatable in the source.
     */
    private List<DocumentChunk> packWithOverlap(String documentId, List<String> pieces, String fullText) {
        List<DocumentChunk> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int chunkIndex  = 0;
        int searchFrom  = 0;

        for (String piece : pieces) {
            String candidate = current.length() == 0 ? piece : current + " " + piece;

            if (candidate.length() > maxChars && current.length() > 0) {
                // Emit the current chunk.
                String chunkText = current.toString().trim();
                int offset = fullText.indexOf(chunkText, searchFrom);
                if (offset < 0) offset = searchFrom;
                chunks.add(new DocumentChunk(documentId, chunkIndex++, chunkText, offset));
                searchFrom = offset + Math.max(1, chunkText.length() - overlapChars);

                // Seed the next chunk with a token-based overlap tail.
                String overlap = tail(chunkText, overlapChars);
                current.setLength(0);
                current.append(overlap).append(" ").append(piece);
            } else {
                current.setLength(0);
                current.append(candidate);
            }
        }

        if (current.length() > 0) {
            String chunkText = current.toString().trim();
            if (!chunkText.isBlank()) {
                int offset = fullText.indexOf(chunkText, searchFrom);
                if (offset < 0) offset = searchFrom;
                chunks.add(new DocumentChunk(documentId, chunkIndex, chunkText, offset));
            }
        }

        return chunks;
    }

    /** Returns the trailing {@code n} characters of {@code s}, snapped to a word boundary. */
    private String tail(String s, int n) {
        if (n <= 0 || s.length() <= n) return s.length() <= n ? s : "";
        String slice = s.substring(s.length() - n);
        int firstSpace = slice.indexOf(' ');
        return firstSpace > 0 ? slice.substring(firstSpace + 1) : slice;
    }
}
