package com.llmbase.llm;

import java.time.Duration;

import org.kissweb.RestClient;
import org.kissweb.json.JSONObject;
import org.kissweb.llm.Ollama;

/**
 * Liveness probes for the configured LLM providers — is the server behind a saved
 * configuration actually reachable right now?  Used by the dashboard's System status
 * section, for both the chat and the embeddings provider.
 * <br><br>
 * What "up" means per provider: <code>mock</code> runs in-process (always up);
 * <code>ollama</code> answers its version endpoint; the cloud providers
 * (<code>openai</code>, <code>anthropic</code>, <code>openrouter</code>) answer their
 * models endpoint with the saved API key accepted.  Probes use short timeouts so a
 * down server delays the dashboard by seconds, not minutes, and never throw.
 */
public final class ProviderProbe {

    /** Probe outcome: up, or down with a human-readable reason. */
    public static final class Result {
        public final boolean up;
        public final String detail;   // why down; empty when up

        Result(boolean up, String detail) {
            this.up = up;
            this.detail = detail;
        }
    }

    private ProviderProbe() {}

    /** Probe the tenant's chat provider. */
    public static Result probeChat(TenantLlmSettings s) {
        return probe(s.getProvider(), s.getServerUrl(), s.getApiKey());
    }

    /** Probe the tenant's embeddings provider. */
    public static Result probeEmbeddings(TenantLlmSettings s) {
        return probe(s.getEmbeddingProvider(), s.getEmbeddingUrl(), s.getEmbeddingApiKey());
    }

    /**
     * Probe one provider.
     *
     * @param provider  mock | ollama | openai | anthropic | openrouter
     * @param serverUrl Ollama server URL; empty means the default local server
     * @param apiKey    API key for the cloud providers
     */
    public static Result probe(String provider, String serverUrl, String apiKey) {
        switch (provider) {
            case "mock":
                return new Result(true, "");
            case "ollama": {
                Ollama ollama = serverUrl == null  ||  serverUrl.isEmpty() ? new Ollama()
                        : new Ollama(serverUrl);
                return ollama.isOllamaUp() ? new Result(true, "")
                        : new Result(false, "the Ollama server is not reachable");
            }
            case "openai": {
                JSONObject headers = new JSONObject();
                headers.put("Authorization", "Bearer " + apiKey);
                return httpProbe("https://api.openai.com/v1/models", headers);
            }
            case "anthropic": {
                JSONObject headers = new JSONObject();
                headers.put("x-api-key", apiKey);
                headers.put("anthropic-version", "2023-06-01");
                return httpProbe("https://api.anthropic.com/v1/models", headers);
            }
            case "openrouter": {
                JSONObject headers = new JSONObject();
                headers.put("Authorization", "Bearer " + apiKey);
                return httpProbe("https://openrouter.ai/api/v1/models", headers);
            }
            default:
                return new Result(false, "unknown provider '" + provider + "'");
        }
    }

    /** GET a cheap authenticated endpoint; 2xx means up. */
    private static Result httpProbe(String url, JSONObject headers) {
        try {
            RestClient rc = new RestClient();
            rc.setTimeouts(Duration.ofSeconds(5), Duration.ofSeconds(10));
            rc.strCall("GET", url, null, headers);
            int code = rc.getResponseCode();
            if (code >= 200  &&  code < 300)
                return new Result(true, "");
            if (code == 401  ||  code == 403)
                return new Result(false, "the API key was rejected");
            return new Result(false, "HTTP " + code);
        } catch (Exception e) {
            return new Result(false, "not reachable");
        }
    }
}
