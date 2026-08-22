package com.llmbase.llm;

import java.util.ArrayList;
import java.util.List;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;

import com.llmbase.Config;

/**
 * One tenant's LLM provider configuration — the <code>llm_settings</code> row in the
 * tenant's schema (V016).  Each tenant selects and configures its own chat provider
 * (mock, local Ollama, OpenAI, Anthropic, or OpenRouter); there is no installation-wide
 * fallback — a tenant without a valid configuration cannot use LLM features.  The
 * installation-wide <code>LlmBase*</code> numeric keys in <code>application.ini</code>
 * supply defaults only for the optional numeric knobs (timeout, max tokens, temperature).
 * <br><br>
 * The <code>embedding*</code> fields configure the independent embeddings provider
 * (vector retrieval).  The system needs both LLMs, so a configuration is valid only
 * when the chat AND embeddings sections both validate.
 * <br><br>
 * Immutable; {@link #load} reads the row through the request's connection, which the
 * connection preparer has already switched to the tenant's schema.
 */
public final class TenantLlmSettings {

    private final String provider;
    private final String model;
    private final String serverUrl;
    private final String apiKey;
    private final Integer timeoutSeconds;
    private final Integer maxTokens;
    private final Double temperature;
    private final boolean externalAllowed;
    private final String embeddingProvider;
    private final String embeddingModel;
    private final String embeddingUrl;
    private final String embeddingApiKey;

    public TenantLlmSettings(String provider, String model, String serverUrl, String apiKey,
                             Integer timeoutSeconds, Integer maxTokens, Double temperature,
                             boolean externalAllowed,
                             String embeddingProvider, String embeddingModel,
                             String embeddingUrl, String embeddingApiKey) {
        this.provider = provider == null ? "" : provider.trim().toLowerCase();
        this.model = trimToEmpty(model);
        this.serverUrl = trimToEmpty(serverUrl);
        this.apiKey = trimToEmpty(apiKey);
        this.timeoutSeconds = timeoutSeconds;
        this.maxTokens = maxTokens;
        this.temperature = temperature;
        this.externalAllowed = externalAllowed;
        this.embeddingProvider = embeddingProvider == null ? "" : embeddingProvider.trim().toLowerCase();
        this.embeddingModel = trimToEmpty(embeddingModel);
        this.embeddingUrl = trimToEmpty(embeddingUrl);
        this.embeddingApiKey = trimToEmpty(embeddingApiKey);
    }

    private static String trimToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    /**
     * Load the tenant's settings through a connection already switched to the tenant's
     * schema.  Returns null when the tenant has not configured an LLM.
     */
    public static TenantLlmSettings load(Connection db) throws Exception {
        Record rec = db.fetchOne("select * from llm_settings where id = 1");
        if (rec == null)
            return null;
        return new TenantLlmSettings(
                rec.getString("provider"),
                rec.getString("model"),
                rec.getString("server_url"),
                rec.getString("api_key"),
                rec.getInt("timeout_seconds"),
                rec.getInt("max_tokens"),
                rec.getDouble("temperature"),
                "Y".equals(rec.getString("external_allowed")),
                rec.getString("embedding_provider"),
                rec.getString("embedding_model"),
                rec.getString("embedding_url"),
                rec.getString("embedding_api_key"));
    }

    /** The chat provider: mock | ollama | openai | anthropic | openrouter. */
    public String getProvider() {
        return provider;
    }

    /** Model name; empty means the provider's default (validation requires one where needed). */
    public String getModel() {
        return model;
    }

    /** Ollama server URL; empty means http://localhost:11434. */
    public String getServerUrl() {
        return serverUrl;
    }

    /** API key for cloud providers; empty for local ones. */
    public String getApiKey() {
        return apiKey;
    }

    /** Request timeout, falling back to the global default when unset. */
    public int getTimeoutSeconds() {
        return timeoutSeconds != null ? timeoutSeconds : Config.get().getTimeoutSeconds();
    }

    /** Max response tokens, falling back to the global default when unset. */
    public int getMaxTokens() {
        return maxTokens != null ? maxTokens : Config.get().getMaxTokens();
    }

    /** Sampling temperature, falling back to the global default when unset. */
    public double getTemperature() {
        return temperature != null ? temperature : Config.get().getTemperature();
    }

    /** Raw nullable values (for the settings screen round-trip). */
    public Integer rawTimeoutSeconds() {
        return timeoutSeconds;
    }

    public Integer rawMaxTokens() {
        return maxTokens;
    }

    public Double rawTemperature() {
        return temperature;
    }

    /** Tenant's consent to send business text to a non-local (cloud) provider. */
    public boolean isExternalAllowed() {
        return externalAllowed;
    }

    /** Independent embeddings provider (vector retrieval): mock | ollama | openai. */
    public String getEmbeddingProvider() {
        return embeddingProvider;
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public String getEmbeddingUrl() {
        return embeddingUrl;
    }

    public String getEmbeddingApiKey() {
        return embeddingApiKey;
    }

    /** True for providers that run on the tenant's own infrastructure. */
    public static boolean isLocalProvider(String provider) {
        return "mock".equals(provider) || "ollama".equals(provider);
    }

    /**
     * Validate everything (chat + embeddings); returns an empty list when usable,
     * otherwise one human-readable problem per entry.  Both saving AND runtime gating
     * require this whole list to be empty — the system needs both the chat and the
     * embeddings LLM, so neither section may be missing or broken.
     */
    public List<String> validate() {
        List<String> problems = validateChat();
        problems.addAll(validateEmbeddings());
        return problems;
    }

    /** Validate only the chat-provider settings. */
    public List<String> validateChat() {
        List<String> problems = new ArrayList<>();
        switch (provider) {
            case "mock":
                break;
            case "ollama":
                if (model.isEmpty())
                    problems.add("A model name is required for Ollama");
                break;
            case "openai":
            case "anthropic":
            case "openrouter":
                if (apiKey.isEmpty())
                    problems.add("An API key is required for " + provider);
                if (model.isEmpty())
                    problems.add("A model name is required for " + provider);
                if (!externalAllowed)
                    problems.add("Sending business data to " + provider
                            + " requires the external-provider consent checkbox");
                break;
            case "":
                problems.add("No LLM provider is selected");
                break;
            default:
                problems.add("Unknown LLM provider '" + provider + "'");
                break;
        }
        return problems;
    }

    /** Validate only the embeddings-provider settings (an embeddings provider is required). */
    public List<String> validateEmbeddings() {
        List<String> problems = new ArrayList<>();
        switch (embeddingProvider) {
            case "mock":
                break;
            case "ollama":
            case "openai":
                if (embeddingModel.isEmpty())
                    problems.add("A model name is required for the embeddings provider");
                if ("openai".equals(embeddingProvider)  &&  embeddingApiKey.isEmpty())
                    problems.add("An API key is required for OpenAI embeddings");
                break;
            case "":
                problems.add("No embeddings provider is selected");
                break;
            default:
                problems.add("Unknown embeddings provider '" + embeddingProvider + "'");
                break;
        }
        return problems;
    }

    /** True when {@link #validate} finds no problems (chat and embeddings). */
    public boolean isValid() {
        return validate().isEmpty();
    }

    /** True when the chat provider alone is usable (the settings screen uses this to point at the broken section). */
    public boolean isChatValid() {
        return validateChat().isEmpty();
    }
}
