package com.example.agent.embedding;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.example.agent.config.AgentProperties;
import com.example.agent.exception.AgentException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.annotation.PostConstruct;

/**
 * Unified embedding client — provider is detected from the agent.model prefix.
 *
 *   gemini-*   → Google Gemini REST API  (text-embedding-004, dim=768)
 *   ollama/*   → Local Ollama REST API   (nomic-embed-text,   dim=768)
 *   openai/*   → OpenAI REST API         (text-embedding-3-small, dim=1536)
 *
 * All providers are called via plain HTTP so there is no SDK version dependency.
 */
@Component
public class EmbeddingClientImpl implements EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingClientImpl.class);

    private static final String GEMINI_EMBED_MODEL  = "gemini-embedding-001";
    private static final String OLLAMA_EMBED_MODEL  = "nomic-embed-text:v1.5";
    private static final String OPENAI_EMBED_MODEL  = "text-embedding-3-small";

    private static final String GEMINI_DEFAULT_BASE = "https://generativelanguage.googleapis.com";
    private static final String OLLAMA_DEFAULT_BASE = "http://localhost:11434";
    private static final String OPENAI_DEFAULT_BASE = "https://api.openai.com/v1";

    private final AgentProperties props;
    private final ObjectMapper    mapper = new ObjectMapper();

    private String     detectedProvider;
    private String     embedModel;
    private String     providerBaseUrl;
    private HttpClient httpClient;

    public EmbeddingClientImpl(AgentProperties props) {
        this.props = props;
    }

    @PostConstruct
    void init() {
        String baseUrl = props.getProvider().getBaseUrl();

        // Provider is driven by the single agent.provider.type switch
        // (falling back to the agent.model prefix for backwards compatibility).
        detectedProvider = com.example.agent.config.LlmModelFactory.resolveProvider(props);

        switch (detectedProvider) {
            case "ollama" -> {
                embedModel      = OLLAMA_EMBED_MODEL;
                providerBaseUrl = (baseUrl != null && !baseUrl.isBlank()) ? baseUrl : OLLAMA_DEFAULT_BASE;
            }
            case "openai", "anthropic" -> {
                detectedProvider = "openai";
                embedModel       = OPENAI_EMBED_MODEL;
                providerBaseUrl  = (baseUrl != null && !baseUrl.isBlank()) ? baseUrl : OPENAI_DEFAULT_BASE;
            }
            default -> {
                detectedProvider = "gemini";
                embedModel       = GEMINI_EMBED_MODEL;
                providerBaseUrl  = GEMINI_DEFAULT_BASE;
            }
        }

        httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        log.info("EmbeddingClientImpl ready — provider={} model={}", detectedProvider, embedModel);
    }

    @Override
    public List<Float> embed(String text) {
        return switch (detectedProvider) {
            case "gemini" -> embedWithGemini(text);
            case "ollama" -> embedWithOllama(text);
            default       -> embedWithOpenAi(text);
        };
    }

    @Override
    public List<List<Float>> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        // OpenAI-compatible endpoints accept an array of inputs in a single request.
        // Gemini and Ollama embedding endpoints are single-input, so we fall back to
        // per-item calls there (each one still benefits from retry/backoff).
        if ("openai".equals(detectedProvider)) {
            return embedBatchWithOpenAi(texts);
        }
        List<List<Float>> out = new ArrayList<>(texts.size());
        for (String t : texts) {
            out.add(embed(t));
        }
        return out;
    }

    // ── Gemini — REST API ────────────────────────────────────────────────────

    private List<Float> embedWithGemini(String text) {
        try {
            String apiKey = resolveApiKey("GOOGLE_API_KEY", "GEMINI_API_KEY");
            if (apiKey == null || apiKey.isBlank()) {
                throw new AgentException("Gemini API key not found. Set GOOGLE_API_KEY/GEMINI_API_KEY environment variable or agent.provider.apiKey in properties.");
            }

            // POST https://generativelanguage.googleapis.com/v1beta/models/{model}:embedContent?key={apiKey}
            String url  = providerBaseUrl + "/v1beta/models/" + embedModel + ":embedContent?key=" + apiKey;
            String body = mapper.writeValueAsString(
                    Map.of("content", Map.of("parts", List.of(Map.of("text", text))))
            );

            HttpResponse<String> resp = post(url, body, null);
            if (resp.statusCode() != 200) {
                throw new AgentException("Gemini embedding HTTP " + resp.statusCode()
                        + ": " + truncate(resp.body(), 200));
            }

            // Response: { "embedding": { "values": [0.1, 0.2, ...] } }
            JsonNode values = mapper.readTree(resp.body()).path("embedding").path("values");
            return parseFloatArray(values);

        } catch (AgentException e) {
            throw e;
        } catch (Exception e) {
            throw new AgentException("Gemini embedding failed: " + e.getMessage(), e);
        }
    }

    // ── Ollama — REST API ────────────────────────────────────────────────────

    private List<Float> embedWithOllama(String text) {
        try {
            String body = mapper.writeValueAsString(
                    Map.of("model", embedModel, "prompt", text)
            );
            HttpResponse<String> resp = post(providerBaseUrl + "/api/embeddings", body, null);
            if (resp.statusCode() != 200) {
                throw new AgentException("Ollama embedding HTTP " + resp.statusCode());
            }
            // Response: { "embedding": [0.1, 0.2, ...] }
            return parseFloatArray(mapper.readTree(resp.body()).path("embedding"));
        } catch (AgentException e) {
            throw e;
        } catch (Exception e) {
            throw new AgentException("Ollama embedding failed: " + e.getMessage(), e);
        }
    }

    // ── OpenAI-compatible — batch REST API ───────────────────────────────────

    private List<List<Float>> embedBatchWithOpenAi(List<String> texts) {
        try {
            String apiKey = resolveApiKey("OPENAI_API_KEY");
            String body   = mapper.writeValueAsString(
                    Map.of("model", embedModel, "input", texts)
            );
            String authHeader = (apiKey != null && !apiKey.isBlank()) ? "Bearer " + apiKey : null;

            HttpResponse<String> resp = post(providerBaseUrl + "/embeddings", body, authHeader);
            if (resp.statusCode() != 200) {
                throw new AgentException("OpenAI batch embedding HTTP " + resp.statusCode()
                        + ": " + truncate(resp.body(), 200));
            }
            // Response: { "data": [ { "index": 0, "embedding": [...] }, ... ] }
            // Order is not guaranteed, so key results by their "index" field.
            JsonNode data = mapper.readTree(resp.body()).path("data");
            List<List<Float>> ordered = new ArrayList<>(java.util.Collections.nCopies(texts.size(), null));
            for (JsonNode item : data) {
                int idx = item.path("index").asInt();
                if (idx >= 0 && idx < ordered.size()) {
                    ordered.set(idx, parseFloatArray(item.path("embedding")));
                }
            }
            return ordered;
        } catch (AgentException e) {
            throw e;
        } catch (Exception e) {
            throw new AgentException("OpenAI batch embedding failed: " + e.getMessage(), e);
        }
    }

    // ── OpenAI-compatible — REST API ─────────────────────────────────────────

    private List<Float> embedWithOpenAi(String text) {
        try {
            String apiKey = resolveApiKey("OPENAI_API_KEY");
            String body   = mapper.writeValueAsString(
                    Map.of("model", embedModel, "input", text)
            );
            String authHeader = (apiKey != null && !apiKey.isBlank()) ? "Bearer " + apiKey : null;

            HttpResponse<String> resp = post(providerBaseUrl + "/embeddings", body, authHeader);
            if (resp.statusCode() != 200) {
                throw new AgentException("OpenAI embedding HTTP " + resp.statusCode()
                        + ": " + truncate(resp.body(), 200));
            }
            // Response: { "data": [ { "embedding": [0.1, 0.2, ...] } ] }
            JsonNode embNode = mapper.readTree(resp.body()).path("data").get(0).path("embedding");
            return parseFloatArray(embNode);
        } catch (AgentException e) {
            throw e;
        } catch (Exception e) {
            throw new AgentException("OpenAI embedding failed: " + e.getMessage(), e);
        }
    }

    // ── Shared helpers ───────────────────────────────────────────────────────
    private String resolveApiKey(String... envVars) {
        for (String envVar : envVars) {
            String fromEnv = System.getenv(envVar);
            if (fromEnv != null && !fromEnv.isBlank()) return fromEnv;
        }
        String fromProp = props.getProvider().getApiKey();
        if (fromProp != null && !fromProp.isBlank()) return fromProp;
        return null;
    }

    // Hard cap on an embedding HTTP response body. A single 3072-dim embedding is well under
    // ~100 KB; anything beyond this cap indicates an unbounded/streaming/error response and is
    // aborted before it can exhaust the heap (the SelectorManager-thread OOM we hit otherwise).
    private static final long MAX_RESPONSE_BYTES = 8L * 1024 * 1024; // 8 MB

    // Retry config for transient embedding failures (rate limits, 5xx, network blips).
    private static final int  MAX_RETRIES   = 3;
    private static final long BASE_BACKOFF_MS = 500L;

    private HttpResponse<String> post(String url, String body, String authHeader) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));

        if (authHeader != null) {
            builder.header("Authorization", authHeader);
        }
        HttpRequest request = builder.build();

        Exception lastError = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                // Read the body as a byte stream and enforce a maximum size, rather than
                // BodyHandlers.ofString() which buffers the entire (possibly unbounded) body.
                HttpResponse<java.io.InputStream> resp =
                        httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());

                byte[] bytes = readBounded(resp.body(), MAX_RESPONSE_BYTES);
                String text  = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                int status   = resp.statusCode();
                log.debug("Embedding HTTP {} — read {} bytes from {} (attempt {})",
                        status, bytes.length, url, attempt + 1);

                // Retry on rate-limit (429) and server errors (5xx); return everything else.
                if ((status == 429 || status >= 500) && attempt < MAX_RETRIES) {
                    sleepBackoff(attempt, status + " response");
                    continue;
                }

                // Re-wrap as a String-typed HttpResponse so callers are unchanged.
                return new StringBodyResponse(resp, text);

            } catch (java.io.IOException | InterruptedException e) {
                // Network error / timeout — retryable.
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                lastError = e;
                if (attempt < MAX_RETRIES) {
                    sleepBackoff(attempt, e.getClass().getSimpleName());
                    continue;
                }
                throw e;
            }
        }
        // Exhausted retries on repeated transient HTTP errors.
        throw new AgentException(
                "Embedding request to " + url + " failed after " + (MAX_RETRIES + 1) + " attempts"
                + (lastError != null ? ": " + lastError.getMessage() : " (transient HTTP errors)"),
                lastError);
    }

    /** Exponential backoff with jitter between retry attempts. */
    private void sleepBackoff(int attempt, String reason) {
        long delay = (long) (BASE_BACKOFF_MS * Math.pow(2, attempt))
                + java.util.concurrent.ThreadLocalRandom.current().nextLong(250);
        log.warn("Embedding call transient failure ({}) — retrying in {}ms (attempt {}/{})",
                reason, delay, attempt + 1, MAX_RETRIES);
        try {
            Thread.sleep(delay);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    /** Reads up to {@code maxBytes} from the stream, throwing if the body exceeds the cap. */
    private byte[] readBounded(java.io.InputStream in, long maxBytes) throws Exception {
        try (in; java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new AgentException("Embedding response exceeded " + maxBytes
                            + " bytes and was aborted to protect memory. This usually means the "
                            + "embedding endpoint returned an unexpected (non-embedding) response.");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    /** Minimal HttpResponse<String> adapter that reuses the original response's status/headers. */
    private record StringBodyResponse(HttpResponse<java.io.InputStream> delegate, String bodyText)
            implements HttpResponse<String> {
        @Override public int statusCode()                 { return delegate.statusCode(); }
        @Override public HttpRequest request()            { return delegate.request(); }
        @Override public java.util.Optional<HttpResponse<String>> previousResponse() { return java.util.Optional.empty(); }
        @Override public java.net.http.HttpHeaders headers() { return delegate.headers(); }
        @Override public String body()                    { return bodyText; }
        @Override public java.util.Optional<javax.net.ssl.SSLSession> sslSession() { return delegate.sslSession(); }
        @Override public URI uri()                        { return delegate.uri(); }
        @Override public HttpClient.Version version()     { return delegate.version(); }
    }

    private List<Float> parseFloatArray(JsonNode node) {
        List<Float> result = new ArrayList<>();
        if (node != null) {
            for (JsonNode v : node) result.add(v.floatValue());
        }
        return result;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}