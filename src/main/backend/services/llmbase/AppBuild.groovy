package services.llmbase

import org.kissweb.json.JSONArray
import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.restServer.ProcessServlet

import com.llmbase.builder.BuildEngine
import com.llmbase.builder.BuildException
import com.llmbase.builder.BuilderService
import com.llmbase.builder.ReplayService
import com.llmbase.catalog.Catalog
import com.llmbase.catalog.CatalogJson
import com.llmbase.llm.LlmNotConfiguredException
import com.llmbase.security.Actor
import com.llmbase.security.Permissions

/**
 * Build endpoints (LLMBase-Spec.md M3): apply a build instruction (ops compiled
 * elsewhere — from M5, by the builder conversation), read the catalog and the
 * build log, export the build script, and replay a script exactly.  All admin.
 */
class AppBuild {

    /**
     * Compile an English BUILD instruction into a plan (LLMBase-Spec.md M5):
     * the tenant's LLM proposes ops, the deterministic validator checks them
     * (one feedback retry), and the PLAN comes back for confirmation —
     * summary, ops, and which ops destroy data.  Nothing is applied here.
     * Required: instruction.
     */
    void propose(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        //  LLM round-trips can outlive the container's default async timeout.
        servlet.setTimeout(0)
        try {
            JSONObject plan = BuilderService.propose(db, Actor.from(servlet),
                    injson.getString("instruction"))
            outjson.put("ok", true)
            outjson.put("summary", plan.getString("summary"))
            outjson.put("ops", plan.getJSONArray("ops"))
            outjson.put("plan", plan.getJSONArray("plan"))
            outjson.put("destructive", plan.getJSONArray("destructive"))
        } catch (BuildException e) {
            db.rollback()
            outjson.put("ok", false)
            outjson.put("problems", new JSONArray(e.getProblems()))
        } catch (LlmNotConfiguredException e) {
            outjson.put("llmSetupRequired", true)
            outjson.put("message", e.getMessage())
        }
    }

    /**
     * Apply one build instruction.  Required: ops (array of build operations).
     * Optional: instruction (the English being compiled — stored with the ops).
     * Returns seq and the normalized ops, or ok=false with problems[].
     */
    void applyInstruction(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        try {
            JSONObject result = BuildEngine.applyInstruction(db, Actor.from(servlet),
                    injson.getString("instruction", ""),
                    injson.getJSONArray("ops"))
            outjson.put("ok", true)
            outjson.put("seq", result.getInt("seq"))
            outjson.put("ops", result.getJSONArray("ops"))
        } catch (BuildException e) {
            db.rollback()
            outjson.put("ok", false)
            outjson.put("problems", new JSONArray(e.getProblems()))
        }
    }

    /**
     * The active application catalog (entities, lookups, relationships, forms,
     * nav) as JSON.  Admin; the per-form/nav reads every user needs live in
     * AppData.
     */
    void catalog(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor.from(servlet).require(db, Permissions.ADMIN)
        outjson.put("catalog", CatalogJson.toJson(Catalog.get(db)))
    }

    /**
     * The build log, NEWEST first (the screen shows recent builds on top and
     * AG-Grid virtualizes long lists; export keeps replay order itself).
     */
    void log(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor.from(servlet).require(db, Permissions.ADMIN)
        outjson.put("rows", db.fetchAllJSON(
                "select seq, instruction_text, ops_json, applied_by, applied_at " +
                "from app_build_log order by seq desc"))
    }

    /**
     * Export the build script: every applied instruction in both forms,
     * replayable into a fresh tenant.
     */
    void exportScript(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        outjson.put("script", ReplayService.exportScript(db, Actor.from(servlet)))
    }

    /**
     * Import a build script into THIS tenant — how another tenant's
     * FUNCTIONALITY arrives (the script carries the application definition,
     * never records; this tenant must not have built anything yet).
     * Required: script.  Optional: replayMode ('exact' — default — replays
     * the ops verbatim; 'reinterpret' re-compiles the English through this
     * tenant's LLM).  Returns applied (instruction count), or ok=false with
     * problems[].
     */
    void applyScript(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        //  Reinterpret round-trips the LLM per instruction.
        servlet.setTimeout(0)
        try {
            int applied = ReplayService.importScript(db, Actor.from(servlet),
                    injson.getJSONObject("script"),
                    injson.getString("replayMode", "exact"))
            outjson.put("ok", true)
            outjson.put("applied", applied)
        } catch (BuildException e) {
            db.rollback()
            outjson.put("ok", false)
            outjson.put("problems", new JSONArray(e.getProblems()))
        } catch (LlmNotConfiguredException e) {
            outjson.put("llmSetupRequired", true)
            outjson.put("message", e.getMessage())
        }
    }
}
