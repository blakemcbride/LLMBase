package services.llmbase

import java.util.Date

import org.kissweb.DateTime
import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.restServer.MainServlet
import org.kissweb.restServer.ProcessServlet
import com.llmbase.LlmBase
import com.llmbase.SafetyCheck
import com.llmbase.llm.ProviderProbe
import com.llmbase.llm.TenantLlmSettings
import com.llmbase.security.Actor
import com.llmbase.security.Permissions

/**
 * LLMBase health/status endpoints.
 */
class Health {

    private static String svnRevision = null
    private static boolean svnRevisionComputed = false

    /**
     * Liveness ping.  Registered in KissInit.groovy to run without authentication,
     * so monitoring can hit it; it reveals nothing but the application version.
     */
    void ping(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        outjson.put("ok", true)
        outjson.put("version", LlmBase.VERSION)
    }

    /**
     * Full status for the dashboard's System status section: version (with the
     * Subversion revision when running from a working copy), database type, server
     * time, and — for the caller's tenant — the chat LLM and the embeddings LLM,
     * each with what is configured and whether its server is reachable right now.
     * Authenticated like any normal service.
     */
    void status(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        outjson.put("version", LlmBase.VERSION)
        String rev = getSvnRevision()
        if (rev != null)
            outjson.put("revision", rev)
        outjson.put("databaseType", MainServlet.getEnvironment("DatabaseType"))
        outjson.put("serverTime", new DateTime(new Date()).format("MM/dd/yyyy h:mm:ss a"))
        TenantLlmSettings s = TenantLlmSettings.load(db)
        outjson.put("llm", describe(s != null && s.isChatValid(),
                s?.getProvider(), s?.getModel(),
                { ProviderProbe.probeChat(s) }))
        outjson.put("embeddings", describe(s != null && s.validateEmbeddings().isEmpty(),
                s?.getEmbeddingProvider(), s?.getEmbeddingModel(),
                { ProviderProbe.probeEmbeddings(s) }))
    }

    /**
     * One provider's status block: {configured} when unusable, otherwise
     * {configured, provider, model, up, detail (when down)}.
     */
    private static JSONObject describe(boolean configured, String provider, String model,
                                       Closure<ProviderProbe.Result> probe) {
        JSONObject json = new JSONObject()
        json.put("configured", configured)
        if (!configured)
            return json
        json.put("provider", provider)
        json.put("model", model)
        ProviderProbe.Result r = probe.call()
        json.put("up", r.up)
        if (!r.up)
            json.put("detail", r.detail)
        return json
    }

    /**
     * The Subversion revision of the running working copy (svnversion output such as
     * "6883" or "6881:6883M"), or null when not running from a working copy (a
     * production WAR) or svn is not installed.  Computed once per server start.
     */
    private static synchronized String getSvnRevision() {
        if (svnRevisionComputed)
            return svnRevision
        svnRevisionComputed = true
        try {
            //  Walk up from the backend directory to the working-copy root (.svn).
            File dir = new File(MainServlet.getApplicationPath()).getAbsoluteFile()
            while (dir != null && !new File(dir, ".svn").isDirectory())
                dir = dir.getParentFile()
            if (dir == null)
                return null
            Process p = new ProcessBuilder("svnversion", dir.getAbsolutePath())
                    .redirectErrorStream(true).start()
            String out = p.getInputStream().getText().trim()
            p.waitFor()
            if (out ==~ /\d+(:\d+)?[MSP]*/)
                svnRevision = out
        } catch (Exception ignored) {
            //  No svnversion on the box: no revision shown.
        }
        return svnRevision
    }

    /**
     * The production safety checklist, computed from the live configuration
     * (Phase 23).  Admin only.  Returns ok (no warnings) and the item list.
     */
    void safetyCheck(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor.from(servlet).require(db, Permissions.ADMIN)
        JSONObject result = SafetyCheck.run(db)
        outjson.put("ok", result.getBoolean("ok"))
        outjson.put("items", result.getJSONArray("items"))
    }
}
