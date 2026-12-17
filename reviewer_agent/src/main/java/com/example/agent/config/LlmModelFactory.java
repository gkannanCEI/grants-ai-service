package com.example.agent.config;

import java.lang.reflect.Field;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Resolves the ADK/LiteLLM model string and configures the runtime environment
 * for the chosen provider — all from a single {@code agent.model} property.
 *
 * ── How the provider is detected ────────────────────────────────────────────
 * The model string itself encodes the provider via its prefix:
 *
 *   "gemini-2.0-flash"              → Google Gemini   (no prefix)
 *   "ollama/llama3"                 → Ollama           (ollama/ prefix)
 *   "openai/gpt-4o"                 → OpenAI           (openai/ prefix)
 *   "anthropic/claude-3-5-sonnet"   → Anthropic        (anthropic/ prefix)
 *
 * ── What this class does per provider ───────────────────────────────────────
 * Gemini   : nothing extra — ADK reads GOOGLE_API_KEY from env automatically.
 * Ollama   : sets OLLAMA_API_BASE system property (default http://localhost:11434).
 * OpenAI   : sets OPENAI_API_BASE + OPENAI_API_KEY system properties.
 * Anthropic: sets ANTHROPIC_API_KEY system property.
 *
 * All base URLs and API keys can be overridden via:
 *   agent.provider.base-url=...
 *   agent.provider.api-key=...
 */
@Component
public class LlmModelFactory {

    private static final Logger log = LoggerFactory.getLogger(LlmModelFactory.class);

    private static final String OLLAMA_DEFAULT_BASE    = "http://localhost:11434";
    private static final String OPENAI_DEFAULT_BASE    = "https://api.openai.com/v1";
    private static final String ANTHROPIC_DEFAULT_BASE = "https://api.anthropic.com";

    // Per-provider default chat models — used when agent.model is left blank.
    private static final String GEMINI_DEFAULT_MODEL    = "gemini-3.6-flash";
    private static final String OLLAMA_DEFAULT_MODEL    = "ollama/gemma3:1b";
    private static final String OPENAI_DEFAULT_MODEL    = "openai/gpt-4o";
    private static final String ANTHROPIC_DEFAULT_MODEL = "anthropic/claude-3-5-sonnet";

    private final AgentProperties props;

    public LlmModelFactory(AgentProperties props) {
        this.props = props;
    }

    /**
     * Returns the ADK-compatible model string and configures the runtime
     * environment for the detected provider.
     *
     * Call once at startup (from {@code ReviewAgent#rootAgent()}).
     */
    public String resolveModelString() {
        String baseUrl = props.getProvider().getBaseUrl();
        String apiKey  = props.getProvider().getApiKey();

        // Resolve the effective model. The one-word agent.provider.type wins:
        // when agent.model is blank, we substitute the selected provider's
        // default model so the whole stack switches from a single property.
        String model = resolveModel(props);

        if (model.startsWith("ollama/")) {
            String base = baseUrl.isBlank() ? OLLAMA_DEFAULT_BASE : baseUrl;
            setIfAbsent("OLLAMA_API_BASE", base);
            log.info("Provider=Ollama  model={}  base={}", model, base);

        } else if (model.startsWith("openai/")) {
            String base = baseUrl.isBlank() ? OPENAI_DEFAULT_BASE : baseUrl;
            setIfAbsent("OPENAI_API_BASE", base);
            if (!apiKey.isBlank()) setIfAbsent("OPENAI_API_KEY", apiKey);
            log.info("Provider=OpenAI  model={}  base={}", model, base);

        } else if (model.startsWith("anthropic/")) {
            String base = baseUrl.isBlank() ? ANTHROPIC_DEFAULT_BASE : baseUrl;
            setIfAbsent("ANTHROPIC_API_BASE", base);
            if (!apiKey.isBlank()) setIfAbsent("ANTHROPIC_API_KEY", apiKey);
            log.info("Provider=Anthropic  model={}  base={}", model, base);

        } else {
            // Gemini or any other ADK-native model. ADK's GenAI client reads the
            // key via System.getenv("GOOGLE_API_KEY" / "GEMINI_API_KEY") — it does
            // NOT read application.properties or system properties. When the user
            // configured the key via agent.provider.api-key (and no real env var
            // is set), inject it into the live process environment so the ADK
            // client can find it. This is why chat works without running env.bat.
            if (!apiKey.isBlank()) {
                setIfAbsent("GOOGLE_API_KEY", apiKey);
                setIfAbsent("GEMINI_API_KEY", apiKey);
                injectEnvIfAbsent("GOOGLE_API_KEY", apiKey);
                injectEnvIfAbsent("GEMINI_API_KEY", apiKey);
            }
            log.info("Provider=Gemini  model={}", model);
        }

        return model;
    }

    // ── Provider resolution (shared with the embedding client) ────────────────

    /** Normalized provider name: gemini | ollama | openai | anthropic. */
    public static String resolveProvider(AgentProperties props) {
        String type = props.getProvider().getType();
        if (type != null && !type.isBlank()) {
            return switch (type.trim().toLowerCase()) {
                case "ollama"    -> "ollama";
                case "openai"    -> "openai";
                case "anthropic" -> "anthropic";
                default          -> "gemini";
            };
        }
        // Backwards-compatible fallback: infer from the agent.model prefix.
        String model = props.getModel();
        if (model != null) {
            if (model.startsWith("ollama/"))    return "ollama";
            if (model.startsWith("openai/"))    return "openai";
            if (model.startsWith("anthropic/")) return "anthropic";
        }
        return "gemini";
    }

    /**
     * The effective chat model string. Honors an explicit agent.model; otherwise
     * returns the default model for the selected provider.
     */
    public static String resolveModel(AgentProperties props) {
        String model = props.getModel();
        if (model != null && !model.isBlank()) {
            return model.trim();
        }
        return switch (resolveProvider(props)) {
            case "ollama"    -> OLLAMA_DEFAULT_MODEL;
            case "openai"    -> OPENAI_DEFAULT_MODEL;
            case "anthropic" -> ANTHROPIC_DEFAULT_MODEL;
            default          -> GEMINI_DEFAULT_MODEL;
        };
    }

    /** The configured API key (trimmed), or empty string if none is set. */
    public String resolveApiKey() {
        String key = props.getProvider().getApiKey();
        return key == null ? "" : key.trim();
    }

    // ── Private helpers ──────────────────────────────────────────────────────

    /**
     * Sets the system property only if not already set by the OS environment.
     * This lets real env vars take precedence over application.properties values.
     */
    private void setIfAbsent(String key, String value) {
        if (System.getProperty(key) == null && System.getenv(key) == null) {
            System.setProperty(key, value);
            log.debug("Set system property {}={}", key, key.contains("KEY") ? "***" : value);
        }
    }

    /**
     * Injects a variable into the LIVE process environment (what
     * {@link System#getenv(String)} returns) only if not already set by the OS.
     *
     * <p>Java provides no public API to mutate the process environment, but
     * libraries such as the Google GenAI client read credentials exclusively via
     * {@code System.getenv}. When the key is supplied through
     * {@code application.properties} rather than a real OS variable, we reflect
     * into the unmodifiable map backing {@code System.getenv} so the key becomes
     * visible to those libraries. Best-effort: failures are logged, not fatal.
     */
    @SuppressWarnings("unchecked")
    private void injectEnvIfAbsent(String key, String value) {
        if (System.getenv(key) != null) {
            return; // real OS env var wins
        }
        try {
            Map<String, String> env = System.getenv();
            Field field = env.getClass().getDeclaredField("m");
            field.setAccessible(true);
            ((Map<String, String>) field.get(env)).put(key, value);
            log.debug("Injected process env {}=*** for GenAI client lookup", key);
        } catch (Exception e) {
            log.warn("Could not inject {} into process environment ({}). "
                    + "If chat reports a missing API key, set {} as an OS environment "
                    + "variable before starting the app.", key, e.getClass().getSimpleName(), key);
        }
    }
}
