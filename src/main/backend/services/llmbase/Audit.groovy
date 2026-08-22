package services.llmbase

import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.restServer.ProcessServlet
import com.llmbase.security.Actor
import com.llmbase.security.Permissions

/**
 * Audit trail queries (tenant-scoped structurally: llm_audit lives in the tenant
 * schema).  Requires llmbase.admin.
 */
class Audit {

    /**
     * Recent audit entries, newest first.  Optional filters: actor, action (substring).
     */
    void recent(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor.from(servlet).require(db, Permissions.ADMIN)
        StringBuilder sql = new StringBuilder("select * from llm_audit where 1=1")
        List<Object> args = []
        String actor = injson.getString("actor", null)
        if (actor != null && !actor.trim().isEmpty()) {
            sql.append(" and actor = ?")
            args.add(actor.trim().toLowerCase())
        }
        String action = injson.getString("action", null)
        if (action != null && !action.trim().isEmpty()) {
            sql.append(" and action like ?")
            args.add("%" + action.trim() + "%")
        }
        sql.append(" order by occurred_at desc, id desc limit 500")
        outjson.put("rows", db.fetchAllJSON(sql.toString(), args.toArray()))
    }
}
