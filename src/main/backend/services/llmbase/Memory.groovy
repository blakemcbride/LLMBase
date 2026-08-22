package services.llmbase

import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.database.Record
import org.kissweb.restServer.ProcessServlet

import com.llmbase.memory.MemoryService
import com.llmbase.security.Actor
import com.llmbase.security.Permissions

/**
 * The Memories screen: remembered generic information in two scopes — the caller's
 * own user-scoped rows and the tenant-wide rows.  Reading requires only the read
 * permission; anything touching tenant scope requires write; user-scoped rows
 * belong to their owner alone (enforced in the engine).
 */
class Memory {

    /**
     * All memories the caller may see.  Returns rows [{id, scope, mem_key,
     * mem_value, created_by, updated_at}], plus canWriteTenant so the screen can
     * offer the tenant scope only to users who may use it.
     */
    void list(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        actor.require(db, Permissions.READ)
        outjson.put("rows", MemoryService.list(db, actor))
        outjson.put("canWriteTenant", actor.has(Permissions.WRITE))
    }

    /**
     * Create or update one memory.  Required: scope (user|tenant), key, value.
     * Optional: id — when editing changed the scope or key, the old row is
     * forgotten first (the upsert would otherwise leave it behind).
     */
    void save(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        actor.require(db, Permissions.READ)
        String scope = injson.getString("scope")
        if (scope != "user"  &&  scope != "tenant")
            throw new Exception("scope must be 'user' or 'tenant'")
        if (scope == "tenant")
            actor.require(db, Permissions.WRITE)
        String key = MemoryService.normalizeKey(injson.getString("key"))
        if (key.isEmpty())
            throw new Exception("The key must contain at least one letter or digit")
        Long id = injson.getLong("id", null)
        if (id != null) {
            Record old = db.fetchOne("select * from llm_memory where id = ?", id)
            if (old != null  &&  (old.getString("scope") != scope  ||  old.getString("mem_key") != key))
                MemoryService.forget(db, actor, id)
        }
        long memoryId = MemoryService.remember(db, actor, scope, key, injson.getString("value"))
        outjson.put("memoryId", memoryId)
    }

    /**
     * Delete one memory (own user-scoped row, or a tenant row with write).
     */
    void forget(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        actor.require(db, Permissions.READ)
        MemoryService.forget(db, actor, injson.getLong("id"))
    }
}
