package services.llmbase

import org.kissweb.json.JSONArray
import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.restServer.ProcessServlet
import com.llmbase.builder.ReplayService
import com.llmbase.db.SchemaMigrator
import com.llmbase.security.Actor
import com.llmbase.security.AuditService
import com.llmbase.tenant.TenantInfo
import com.llmbase.tenant.TenantProvisioner
import com.llmbase.tenant.TenantRegistry
import com.llmbase.tenant.TenantSchema

/**
 * Tenant provisioning and overview.  Available only to users of the special administration
 * tenant ('admin') — tenant administration is gated purely by membership in that tenant, so
 * every admin-tenant user can administer tenants and no other tenant's users can.
 */
class TenantAdmin {

    private static void requireAdminTenant() {
        TenantInfo current = TenantRegistry.getCurrent()
        if (current == null || !TenantProvisioner.ADMIN_SHORT_NAME.equals(current.getShortName()))
            throw new Exception("Tenant administration is available only to users of the administration company")
    }

    /**
     * Provisioning/deletion leave the connection on the public schema; point it
     * back at the caller's (administration) tenant so the audit row lands in
     * their llm_audit rather than being silently dropped.
     */
    private static void restoreCallerSchema(Connection db) {
        TenantSchema.use(db, TenantRegistry.getCurrent().getTenantId())
    }

    /**
     * All tenants with their schema versions.
     */
    void list(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        requireAdminTenant()
        Map<String, Integer> versions = SchemaMigrator.versions(db)
        JSONArray rows = new JSONArray()
        for (TenantInfo ti : TenantRegistry.all()) {
            JSONObject row = new JSONObject()
            row.put("tenantId", ti.getTenantId())
            row.put("shortName", ti.getShortName())
            row.put("name", ti.getName())
            row.put("enabled", ti.isEnabled())
            row.put("schemaVersion", versions.get(ti.getTenantId()))
            rows.put(row)
        }
        outjson.put("rows", rows)
        outjson.put("masterVersion", versions.get("master"))
        outjson.put("adminVersion", versions.get("admin"))
    }

    /**
     * Provision a new tenant with its first tenant-admin user.
     * Required: shortName, name, firstUserName, firstUserPassword.  Optional:
     * enabled (default true); script (a build script exported from another
     * tenant — the new tenant is built from it, and a failed replay removes
     * the tenant entirely); replayMode ('exact' — default — replays the ops
     * verbatim; 'reinterpret' re-compiles the English through YOUR tenant's
     * LLM, a fresh derivation that may differ).
     */
    void create(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        requireAdminTenant()
        JSONObject script = injson.getJSONObject("script")
        TenantInfo ti
        if (script != null && script.getJSONArray("instructions", true).length() > 0) {
            //  Replays (especially reinterpret, which round-trips the LLM per
            //  instruction) can outlive the default async timeout.
            servlet.setTimeout(0)
            ti = ReplayService.provisionTenant(db, actor,
                    injson.getString("shortName"),
                    injson.getString("name"),
                    injson.getString("firstUserName"),
                    injson.getString("firstUserPassword"),
                    script,
                    injson.getString("replayMode", "exact"))
        } else
            ti = TenantProvisioner.createTenant(db,
                    injson.getString("shortName"),
                    injson.getString("name"),
                    injson.getBoolean("enabled", true),
                    injson.getString("firstUserName"),
                    injson.getString("firstUserPassword"))
        restoreCallerSchema(db)
        AuditService.success(db, actor, "tenant.create", "tenant", 0, ti.getShortName() + " (" + ti.getTenantId() + ")"
                + (script != null ? " from build script (" + injson.getString("replayMode", "exact") + ")" : ""))
        outjson.put("tenantId", ti.getTenantId())
    }

    /**
     * Export an EXISTING tenant's built functionality as a build script —
     * the application definition and build conversation, never any records —
     * without needing to log into that tenant.  Pair with importScript to
     * give one tenant's functionality to another.  Required: tenantId.
     */
    void exportScript(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        requireAdminTenant()
        String tenantId = injson.getString("tenantId")
        TenantInfo ti = TenantRegistry.getById(tenantId)
        if (ti == null)
            throw new Exception("Unknown tenant: " + tenantId)
        try {
            TenantSchema.use(db, tenantId)
            outjson.put("script", ReplayService.exportScript(db, actor))
        } finally {
            restoreCallerSchema(db)
        }
        AuditService.success(db, actor, "tenant.exportScript", "tenant", 0,
                ti.getShortName() + " (" + tenantId + ") functionality exported")
    }

    /**
     * Import a build script into an EXISTING tenant — giving one tenant's
     * built FUNCTIONALITY to another without sharing any data (the script
     * carries only the application definition and the build conversation;
     * the receiving tenant gets the whole application, empty).  The target
     * must not have built anything yet.  Required: tenantId, script.
     * Optional: replayMode ('exact' — default; 'reinterpret' re-compiles the
     * English through YOUR tenant's LLM).
     */
    void importScript(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        requireAdminTenant()
        String tenantId = injson.getString("tenantId")
        TenantInfo ti = TenantRegistry.getById(tenantId)
        if (ti == null)
            throw new Exception("Unknown tenant: " + tenantId)
        String mode = injson.getString("replayMode", "exact")
        //  Reinterpret round-trips the LLM per instruction.
        servlet.setTimeout(0)
        try {
            TenantSchema.use(db, tenantId)
            int applied = ReplayService.importScript(db, actor,
                    injson.getJSONObject("script"), mode)
            restoreCallerSchema(db)
            AuditService.success(db, actor, "tenant.importScript", "tenant", 0,
                    ti.getShortName() + " (" + tenantId + ") received " + applied
                    + " instruction(s), mode " + mode)
            outjson.put("ok", true)
            outjson.put("applied", applied)
        } catch (com.llmbase.builder.BuildException e) {
            db.rollback()
            restoreCallerSchema(db)
            outjson.put("ok", false)
            outjson.put("problems", new JSONArray(e.getProblems()))
        }
    }

    /**
     * TOTALLY delete a tenant — its schema and everything it ever held, plus
     * its control-plane rows.  Irreversible (disable a tenant instead to lock
     * it out reversibly).  The administration tenant can never be deleted
     * (also enforced inside TenantProvisioner).  Required: tenantId.
     */
    void delete(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        requireAdminTenant()
        String tenantId = injson.getString("tenantId")
        TenantInfo ti = TenantRegistry.getById(tenantId)
        if (ti == null)
            throw new Exception("Unknown tenant: " + tenantId)
        TenantProvisioner.deleteTenant(db, tenantId)
        restoreCallerSchema(db)
        AuditService.success(db, actor, "tenant.delete", "tenant", 0,
                ti.getShortName() + " (" + tenantId + ") DELETED with all its data")
        outjson.put("ok", true)
    }

    /**
     * Enable or disable a tenant.  Required: tenantId, enabled.
     */
    void setEnabled(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        requireAdminTenant()
        String tenantId = injson.getString("tenantId")
        boolean enabled = injson.getBoolean("enabled")
        if (TenantRegistry.getById(tenantId) == null)
            throw new Exception("Unknown tenant: " + tenantId)
        db.execute("update admin.tenant set enabled = ? where tenant_id = ?", enabled ? "Y" : "N", tenantId)
        db.commit()
        TenantRegistry.load(db)
        AuditService.success(db, actor, "tenant.setEnabled", "tenant", 0, tenantId + " -> " + (enabled ? "Y" : "N"))
    }
}
