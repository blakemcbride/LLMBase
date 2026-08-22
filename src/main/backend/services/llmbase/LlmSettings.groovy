package services.llmbase

import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.database.Record
import org.kissweb.restServer.ProcessServlet

import com.llmbase.Config
import com.llmbase.llm.Embeddings
import com.llmbase.llm.LlmClient
import com.llmbase.llm.LlmClients
import com.llmbase.llm.TenantLlmSettings
import com.llmbase.security.Actor
import com.llmbase.security.AuditService
import com.llmbase.security.Permissions
import com.llmbase.tenant.TenantRegistry

/**
 * Per-tenant LLM provider configuration (the llm_settings row in the caller's tenant
 * schema).  Each tenant selects its own provider — mock, local Ollama, OpenAI,
 * Anthropic, or OpenRouter — with its model, credentials, and options.  Reading and
 * writing requires llmbase.admin; status is available to every user (the shell uses it
 * to route an unconfigured tenant to this screen).  API keys are write-only: they are
 * never returned to the browser.
 */
class LlmSettings {

    /**
     * Configuration status for the caller's tenant: configured (a fully valid
     * configuration is saved — the system requires both the chat and the embeddings
     * LLM), canConfigure (caller holds llmbase.admin), and problems (why the current
     * settings are not usable).
     */
    void status(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        TenantLlmSettings s = TenantLlmSettings.load(db)
        List<String> problems = s == null ? ["No LLM provider is configured"] : s.validate()
        outjson.put("configured", s != null && problems.isEmpty())
        outjson.put("canConfigure", Actor.from(servlet).has(Permissions.ADMIN))
        outjson.put("problems", problems)
    }

    /**
     * The tenant's current settings for the settings screen.  API keys are masked:
     * only apiKeySet / embeddingApiKeySet booleans are returned.
     */
    void getSettings(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor.from(servlet).require(db, Permissions.ADMIN)
        TenantLlmSettings s = TenantLlmSettings.load(db)
        outjson.put("configured", s != null)
        outjson.put("provider", s == null ? "" : s.getProvider())
        outjson.put("model", s == null ? "" : s.getModel())
        outjson.put("serverUrl", s == null ? "" : s.getServerUrl())
        outjson.put("apiKeySet", s != null && !s.getApiKey().isEmpty())
        outjson.put("timeoutSeconds", s == null ? null : s.rawTimeoutSeconds())
        outjson.put("maxTokens", s == null ? null : s.rawMaxTokens())
        outjson.put("temperature", s == null ? null : s.rawTemperature())
        outjson.put("externalAllowed", s != null && s.isExternalAllowed())
        outjson.put("embeddingProvider", s == null ? "" : s.getEmbeddingProvider())
        outjson.put("embeddingModel", s == null ? "" : s.getEmbeddingModel())
        outjson.put("embeddingUrl", s == null ? "" : s.getEmbeddingUrl())
        outjson.put("embeddingApiKeySet", s != null && !s.getEmbeddingApiKey().isEmpty())
    }

    /**
     * Save the tenant's settings.  Required: provider.  Optional: model, serverUrl,
     * apiKey (blank keeps the stored key), timeoutSeconds, maxTokens, temperature,
     * externalAllowed, embeddingProvider, embeddingModel, embeddingUrl,
     * embeddingApiKey (blank keeps the stored key).  Rejected (saved=false, problems
     * returned) when the resulting configuration is not valid.
     */
    void saveSettings(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        actor.require(db, Permissions.ADMIN)
        TenantLlmSettings candidate = merge(injson, db)
        List<String> problems = candidate.validate()
        if (!problems.isEmpty()) {
            outjson.put("saved", false)
            outjson.put("problems", problems)
            return
        }
        Record rec = db.fetchOne("select * from llm_settings where id = 1")
        boolean isNew = rec == null
        if (isNew) {
            rec = db.newRecord("llm_settings")
            rec.set("id", 1)
        }
        //  Unset optional fields are stored as NULL (the embedding_provider check
        //  constraint, for one, allows NULL but not an empty string).
        rec.set("provider", candidate.getProvider())
        rec.set("model", nullIfEmpty(candidate.getModel()))
        rec.set("server_url", nullIfEmpty(candidate.getServerUrl()))
        rec.set("api_key", nullIfEmpty(candidate.getApiKey()))
        rec.set("timeout_seconds", candidate.rawTimeoutSeconds())
        rec.set("max_tokens", candidate.rawMaxTokens())
        rec.set("temperature", candidate.rawTemperature())
        rec.set("external_allowed", candidate.isExternalAllowed() ? "Y" : "N")
        rec.set("embedding_provider", nullIfEmpty(candidate.getEmbeddingProvider()))
        rec.set("embedding_model", nullIfEmpty(candidate.getEmbeddingModel()))
        rec.set("embedding_url", nullIfEmpty(candidate.getEmbeddingUrl()))
        rec.set("embedding_api_key", nullIfEmpty(candidate.getEmbeddingApiKey()))
        rec.set("updated_by", actor.getUsername())
        rec.set("updated_at", new java.util.Date())
        if (isNew)
            rec.addRecord()
        else
            rec.update()
        LlmClients.reset(TenantRegistry.getCurrent().getTenantId())
        AuditService.success(db, actor, "llm_settings.save", "llm_settings", 1L,
                "provider=" + candidate.getProvider() + " model=" + candidate.getModel())
        outjson.put("saved", true)
    }

    /**
     * Test the candidate CHAT settings with one small live completion (nothing is
     * saved).  Same inputs as saveSettings; a blank apiKey uses the stored key.
     * Returns ok and, on failure, message.
     */
    void testSettings(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor.from(servlet).require(db, Permissions.ADMIN)
        //  LLM round-trips can outlive the container's default async timeout.
        servlet.setTimeout(0)
        TenantLlmSettings candidate = merge(injson, db)
        List<String> problems = candidate.validateChat()
        if (!problems.isEmpty()) {
            outjson.put("ok", false)
            outjson.put("message", String.join("; ", problems))
            return
        }
        try {
            LlmClient client = LlmClients.createForTest(candidate)
            JSONObject res = client.classifyIntent("Connectivity test — please classify this message.",
                    new JSONObject())
            outjson.put("ok", res.has("intent"))
            if (!res.has("intent"))
                outjson.put("message", "The provider answered but not in the expected form")
        } catch (Exception e) {
            outjson.put("ok", false)
            outjson.put("message", e.getMessage())
        }
    }

    /**
     * Test the candidate EMBEDDINGS settings with one real embedding round-trip
     * (nothing is saved).  Same inputs as saveSettings; a blank embeddingApiKey uses
     * the stored key.  Returns ok and dimension, or a failure message.
     */
    void testEmbeddingSettings(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor.from(servlet).require(db, Permissions.ADMIN)
        servlet.setTimeout(0)
        TenantLlmSettings candidate = merge(injson, db)
        if (candidate.getEmbeddingProvider().isEmpty()) {
            outjson.put("ok", false)
            outjson.put("message", "No embeddings provider is selected")
            return
        }
        List<String> problems = candidate.validateEmbeddings()
        if (!problems.isEmpty()) {
            outjson.put("ok", false)
            outjson.put("message", String.join("; ", problems))
            return
        }
        try {
            double[] v = Embeddings.embed(candidate, "Connectivity test.")
            outjson.put("ok", true)
            outjson.put("dimension", v.length)
        } catch (Exception e) {
            outjson.put("ok", false)
            outjson.put("message", e.getMessage())
        }
    }

    /**
     * Re-embed every memory in the caller's tenant with the configured embeddings
     * provider.  Run after enabling vector retrieval with memories already stored,
     * or after changing the embedding model (which changes the vector space, so old
     * and new embeddings must not be mixed).  Returns ok and memoryCount, or a
     * failure message.
     */
    void reindexEmbeddings(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        actor.require(db, Permissions.ADMIN)
        //  Embedding everything can take a while.
        servlet.setTimeout(0)
        if (!Config.get().isVectorEnabled()) {
            outjson.put("ok", false)
            outjson.put("message", "Vector retrieval is disabled system-wide (LlmBaseVectorEnabled)")
            return
        }
        try {
            int m = com.llmbase.memory.MemoryService.reindexAll(db)
            AuditService.success(db, actor, "llm_settings.reindex", "llm_memory", 0L,
                    "memories=" + m)
            outjson.put("ok", true)
            outjson.put("memoryCount", m)
        } catch (Exception e) {
            outjson.put("ok", false)
            outjson.put("message", e.getMessage())
        }
    }

    private static String nullIfEmpty(String s) {
        return s == null || s.isEmpty() ? null : s
    }

    /**
     * Build the candidate settings from the request, folding in the stored API keys
     * when the request leaves them blank (keys are write-only on the screen).
     */
    private static TenantLlmSettings merge(JSONObject injson, Connection db) {
        TenantLlmSettings stored = TenantLlmSettings.load(db)
        String apiKey = injson.getString("apiKey", "").trim()
        if (apiKey.isEmpty() && stored != null)
            apiKey = stored.getApiKey()
        String embeddingApiKey = injson.getString("embeddingApiKey", "").trim()
        if (embeddingApiKey.isEmpty() && stored != null)
            embeddingApiKey = stored.getEmbeddingApiKey()
        return new TenantLlmSettings(
                injson.getString("provider", ""),
                injson.getString("model", ""),
                injson.getString("serverUrl", ""),
                apiKey,
                injson.getInt("timeoutSeconds", null),
                injson.getInt("maxTokens", null),
                injson.getDouble("temperature", null),
                injson.getBoolean("externalAllowed", false),
                injson.getString("embeddingProvider", ""),
                injson.getString("embeddingModel", ""),
                injson.getString("embeddingUrl", ""),
                embeddingApiKey)
    }
}
