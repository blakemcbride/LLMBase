package services.llmbase

import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.restServer.ProcessServlet
import com.llmbase.obs.Metrics
import com.llmbase.security.Actor
import com.llmbase.security.Permissions

/**
 * Observability endpoints.  The in-memory counters aggregate across tenants since
 * the server started; the durable per-tenant records remain llm_tool_call and
 * llm_audit.  Admin only.
 */
class Observability {

    /**
     * The full metrics snapshot: LLM calls by operation/provider (count, errors,
     * average latency, last error), retrieval hit counts, and tool-call outcomes.
     */
    void snapshot(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor.from(servlet).require(db, Permissions.ADMIN)
        JSONObject snap = Metrics.snapshot()
        outjson.put("llm", snap.getJSONArray("llm"))
        outjson.put("retrieval", snap.getJSONObject("retrieval"))
        outjson.put("tools", snap.getJSONArray("tools"))
    }
}
