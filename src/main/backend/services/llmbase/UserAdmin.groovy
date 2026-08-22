package services.llmbase

import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.restServer.ProcessServlet
import com.llmbase.security.Actor
import com.llmbase.security.PermissionService
import com.llmbase.security.Permissions
import com.llmbase.security.UserAdminService

/**
 * Tenant user and role administration (requires llmbase.user.admin).  Operates on the
 * caller's tenant only — users and roles live inside the tenant schema.
 */
class UserAdmin {

    /**
     * All users of the caller's tenant, with their roles; plus the available roles.
     */
    void list(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor.from(servlet).require(db, Permissions.USER_ADMIN)
        outjson.put("rows", UserAdminService.listUsers(db))
        def roles = new org.kissweb.json.JSONArray()
        for (def r : PermissionService.listRoles(db))
            roles.put(r.getString("name"))
        outjson.put("availableRoles", roles)
    }

    /**
     * Create a user.  Required: userName, password.  Optional: active (default true),
     * roles (array of role names, default [readonly]).
     */
    void create(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        List<String> roles = jsonRoles(injson, ["readonly"])
        int id = UserAdminService.createUser(db,
                injson.getString("userName"),
                injson.getString("password"),
                injson.getBoolean("active", true),
                roles,
                Actor.from(servlet))
        outjson.put("id", id)
    }

    /**
     * Update a user.  Required: id, active, roles.  Optional: password (resets when given).
     */
    void update(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        UserAdminService.updateUser(db,
                injson.getInt("id"),
                injson.getBoolean("active", true),
                injson.getString("password", null),
                jsonRoles(injson, []),
                Actor.from(servlet))
    }

    /**
     * Delete a user.  Required: id.
     */
    void delete(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        UserAdminService.deleteUser(db, injson.getInt("id"), Actor.from(servlet))
    }

    private static List<String> jsonRoles(JSONObject injson, List<String> dflt) {
        if (!injson.has("roles"))
            return dflt
        def arr = injson.getJSONArray("roles")
        List<String> roles = []
        for (int i = 0; i < arr.length(); i++)
            roles.add(arr.getString(i))
        return roles
    }
}
