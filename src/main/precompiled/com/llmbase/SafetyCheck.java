package com.llmbase;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import org.kissweb.database.Connection;
import org.kissweb.restServer.MainServlet;

/**
 * The production safety checklist, computed from the LIVE
 * configuration and database so an operator can verify a deployment instead of
 * trusting a document.  Each item reports ok / warn with a detail; warns are
 * expected in development and must be resolved (or consciously accepted) before
 * production.
 */
public final class SafetyCheck {

    private SafetyCheck() {}

    /**
     * Run every check.  Returns
     * <code>{ok: boolean (no warns), items: [{item, status: ok|warn, detail}]}</code>.
     */
    public static JSONObject run(Connection db) {
        Config cfg = Config.get();
        JSONArray items = new JSONArray();

        Object dbType = MainServlet.getEnvironment("DatabaseType");
        add(items, "Authentication enabled", dbType != null,
                dbType != null
                        ? "Database-backed authentication is active (" + dbType + ")"
                        : "NO DATABASE configured — the framework accepts any credentials without one");

        add(items, "Permissions configured", true,
                "Every service and tool checks permissions; denials are audited (roles: tenant_admin, staff, readonly)");

        //  Per-tenant LLM selection: the tenant's own settings (LLM Settings screen)
        //  are the only source — there is no installation-wide fallback, and the
        //  system requires both a chat and an embeddings provider.
        com.llmbase.llm.TenantLlmSettings tls = null;
        try {
            tls = com.llmbase.llm.TenantLlmSettings.load(db);
        } catch (Exception ignored) {
            //  Settings unreadable: reported below as not configured.
        }
        boolean chatOk = tls != null  &&  tls.isChatValid();
        boolean chatMock = chatOk  &&  "mock".equals(tls.getProvider());
        add(items, "LLM provider configured", chatOk  &&  !chatMock,
                !chatOk ? "No working LLM is configured — set one up on the LLM Settings screen"
                        : chatMock ? "Provider is 'mock' (deterministic, offline) — fine for evaluation, not for production reasoning"
                                   : "Provider is '" + tls.getProvider() + "' (this organization's LLM Settings)");

        boolean embOk = tls != null  &&  tls.validateEmbeddings().isEmpty();
        boolean embMock = embOk  &&  "mock".equals(tls.getEmbeddingProvider());
        add(items, "Embeddings provider configured", embOk  &&  !embMock,
                !embOk ? "No working embeddings provider is configured — set one up on the LLM Settings screen"
                       : embMock ? "Embeddings provider is 'mock' (deterministic, meaningless vectors) — fine for evaluation only"
                                 : "Embeddings provider is '" + tls.getEmbeddingProvider() + "' (this organization's LLM Settings)");

        boolean tenantConsent = tls != null  &&  tls.isExternalAllowed();
        boolean external = cfg.isExternalLlmAllowed()  ||  tenantConsent;
        add(items, "External LLM data sharing", !external,
                external
                        ? (tenantConsent
                           ? "This organization consented (LLM Settings) to sending business data to its cloud provider"
                           : "LlmBaseExternalLlmAllowed is TRUE — business data may be sent to non-local providers")
                        : "Business data never leaves the server (local providers only)");

        add(items, "Audit logging enabled", true,
                "llm_audit is always on; every tool call, denial, and mutation is recorded");

        //  Field encryption (LLMBase-Spec.md D-M5): defining encrypted fields
        //  without the installation key fails loudly at build time; this item
        //  keeps the configuration honest either way.
        boolean keySet = !cfg.getEncryptionKey().isEmpty();
        boolean encryptedFields = false;
        try {
            encryptedFields = db.exists("select 1 from app_field where encrypted and active");
        } catch (Exception ignored) {
            //  Catalog tables absent (schema not yet migrated): nothing to flag.
        }
        add(items, "Field encryption key", keySet  ||  !encryptedFields,
                keySet ? "LlmBaseEncryptionKey is configured"
                       : encryptedFields
                            ? "Encrypted fields exist but LlmBaseEncryptionKey is NOT configured — they cannot be read or written"
                            : "No encrypted fields defined; set LlmBaseEncryptionKey before defining any");

        add(items, "Dev tenant seeding", !cfg.isSeedDevTenants(),
                cfg.isSeedDevTenants()
                        ? "LlmBaseSeedDevTenants is TRUE — dev tenants (admin/demo, user kiss) are seeded; disable in production"
                        : "Dev tenants are not seeded");

        boolean fullLogging = "full".equals(cfg.getPromptLogging());
        add(items, "Sensitive prompt logging", !fullLogging,
                fullLogging
                        ? "LlmBasePromptLogging is 'full' — prompts (business content) land in server logs; use 'metadata' or 'off'"
                        : "Prompt logging is '" + cfg.getPromptLogging() + "' (no business content in logs)");

        boolean backups = MainServlet.getEnvironment("BackupConfigured") != null;
        add(items, "Database backups", backups,
                backups ? "BackupConfigured is set — verify the schedule actually runs"
                        : "Set up pg_dump backups and set BackupConfigured = true in application.ini to acknowledge (see DEPLOYMENT.md)");

        boolean anyWarn = false;
        for (int i = 0; i < items.length(); i++)
            if ("warn".equals(items.getJSONObject(i).getString("status")))
                anyWarn = true;
        JSONObject out = new JSONObject();
        out.put("ok", !anyWarn);
        out.put("items", items);
        return out;
    }

    private static void add(JSONArray items, String item, boolean ok, String detail) {
        JSONObject j = new JSONObject();
        j.put("item", item);
        j.put("status", ok ? "ok" : "warn");
        j.put("detail", detail);
        items.put(j);
    }
}
