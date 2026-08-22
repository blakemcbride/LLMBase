package com.llmbase.llm;

import java.util.concurrent.ConcurrentHashMap;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.database.Connection;

import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantRegistry;

/**
 * Provider selection.  Each tenant configures its own providers on the LLM settings
 * screen (the <code>llm_settings</code> row in its schema — {@link TenantLlmSettings}).
 * There is no installation-wide fallback: a tenant whose configuration is missing or
 * invalid — the chat AND embeddings sections must both validate — gets
 * {@link LlmNotConfiguredException}, which interactive surfaces turn into "please set
 * up your LLM" navigation.
 * <br><br>
 * Business code always obtains its client here; never construct a provider directly.
 * The connection preparer calls {@link #ensureLoaded} as each request is switched to
 * its tenant, so {@link #get()} is cheap (one map lookup) and needs no database access.
 */
public final class LlmClients {

    private static final Logger logger = LogManager.getLogger("llmbase.llm");

    /** Cache entry: a working client, or the reason there isn't one. */
    private static final class Entry {
        final LlmClient client;    // null when not configured / invalid
        final String problem;      // human-readable, for the exception message

        Entry(LlmClient client, String problem) {
            this.client = client;
            this.problem = problem;
        }
    }

    private static final ConcurrentHashMap<String, Entry> byTenant = new ConcurrentHashMap<>();

    private LlmClients() {}

    /**
     * The LLM client for the current request's tenant.
     *
     * @throws LlmNotConfiguredException when there is no tenant context or the tenant
     *         has no valid configuration (chat and embeddings are both required)
     */
    public static LlmClient get() throws LlmException {
        TenantInfo ti = TenantRegistry.getCurrent();
        if (ti == null)
            throw new LlmNotConfiguredException("No tenant context is associated with this request");
        Entry e = byTenant.get(ti.getTenantId());
        if (e != null  &&  e.client != null)
            return e.client;
        throw new LlmNotConfiguredException("This organization has no working LLM configured"
                + (e != null  &&  e.problem != null ? " (" + e.problem + ")" : "")
                + "; an administrator must set one up on the LLM Settings screen");
    }

    /**
     * Load (once) the tenant's client from its <code>llm_settings</code> row.  Called by
     * the connection preparer with the request's connection, already switched to the
     * tenant's schema.  Never throws: a missing or invalid configuration is cached as
     * such and surfaces later, from {@link #get()}, only on actual LLM use.
     */
    public static void ensureLoaded(Connection db, TenantInfo ti) {
        if (byTenant.containsKey(ti.getTenantId()))
            return;
        Entry entry;
        try {
            TenantLlmSettings s = TenantLlmSettings.load(db);
            if (s == null)
                entry = new Entry(null, "no LLM provider is configured");
            else {
                //  Full validity: the system needs both the chat and the embeddings LLM.
                java.util.List<String> problems = s.validate();
                if (problems.isEmpty())
                    entry = new Entry(new MeteredLlmClient(create(s)), null);
                else
                    entry = new Entry(null, String.join("; ", problems));
            }
        } catch (Exception e) {
            logger.error("Loading llm_settings for tenant " + ti.getShortName() + " failed", e);
            entry = new Entry(null, "the LLM configuration could not be read");
        }
        byTenant.putIfAbsent(ti.getTenantId(), entry);
    }

    /**
     * Build an unmetered client from candidate settings (the settings screen's Test
     * button — nothing is cached).  The settings must already validate.
     */
    public static LlmClient createForTest(TenantLlmSettings s) {
        return create(s);
    }

    /**
     * Drop one tenant's cached client so the next request reloads its configuration
     * (called after the settings screen saves).
     */
    public static void reset(String tenantId) {
        byTenant.remove(tenantId);
    }

    /**
     * Drop every cached client so the next request re-reads configuration
     * (used by tests and after configuration changes).
     */
    public static synchronized void reset() {
        byTenant.clear();
    }

    /** Build a client from one tenant's settings. */
    private static LlmClient create(TenantLlmSettings s) {
        switch (s.getProvider()) {
            case "mock":
                return new MockLlmClient();
            case "ollama":
                return new OllamaLlmClient(s);
            case "openai":
                return new OpenAiLlmClient(s);
            case "anthropic":
                return new AnthropicLlmClient(s);
            case "openrouter":
                return new OpenRouterLlmClient(s);
            default:
                throw new IllegalStateException("Unknown LLM provider '" + s.getProvider()
                        + "' (expected mock | ollama | openai | anthropic | openrouter)");
        }
    }
}
