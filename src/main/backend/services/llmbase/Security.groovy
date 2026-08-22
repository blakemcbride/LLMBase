package services.llmbase

import org.kissweb.json.JSONArray
import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.restServer.ProcessServlet
import com.llmbase.security.Actor
import com.llmbase.security.AuditService
import com.llmbase.security.UserAdminService
import com.llmbase.tenant.TenantRegistry

/**
 * Session security information for the front-end (used to show/hide UI actions;
 * enforcement always happens server-side).
 */
class Security {

    /**
     * The caller's effective permissions and tenant.
     */
    void myPermissions(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        outjson.put("username", actor.getUsername())
        outjson.put("permissions", new JSONArray(actor.getPermissions()))
        def tenant = TenantRegistry.getCurrent()
        if (tenant != null) {
            outjson.put("tenantName", tenant.getName())
            outjson.put("tenantShortName", tenant.getShortName())
        }
    }

    /**
     * Self-service password change for the currently logged-in user (any tenant, any role).
     * Requires the user's current password; the new password is validated and confirmed on the
     * client.  Returns <code>ok=false</code> with a message when the current password is wrong.
     */
    void changeMyPassword(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        Actor actor = Actor.from(servlet)
        String newPassword = injson.has("newPassword") ? injson.getString("newPassword") : null
        if (newPassword == null || newPassword.trim().isEmpty()) {
            outjson.put("ok", false)
            outjson.put("message", "New password is required")
            return
        }
        String currentPassword = injson.has("currentPassword") ? injson.getString("currentPassword") : null
        boolean ok = UserAdminService.changeOwnPassword(db, actor.getUsername(), currentPassword, newPassword)
        outjson.put("ok", ok)
        if (ok)
            AuditService.success(db, actor, "user.changePassword", "user", 0, "self-service")
        else
            outjson.put("message", "Your current password is incorrect")
    }
}
