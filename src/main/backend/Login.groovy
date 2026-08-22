import org.kissweb.json.JSONArray
import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.database.Record
import org.kissweb.restServer.ProcessServlet
import org.kissweb.restServer.UserCache
import org.kissweb.restServer.UserData
import org.kissweb.PasswordHash
import com.llmbase.security.Actor
import com.llmbase.security.PermissionService
import com.llmbase.security.UserAdminService
import com.llmbase.tenant.LlmBaseConnectionPreparer
import com.llmbase.tenant.TenantInfo
import com.llmbase.tenant.TenantRegistry
import com.llmbase.tenant.TenantSchema

/**
 * Multi-tenant user authentication.  A login supplies the tenant
 * short name (the "company" field), a username, and a password.  The tenant resolves via
 * the in-memory TenantRegistry; authentication then runs against the <code>users</code> table
 * inside that tenant's schema.  On success the tenant is stored in the session's
 * UserData, which the per-request connection preparer uses to switch every subsequent
 * request to the tenant's schema — keeping all web services tenant-neutral.
 * <br><br>
 * Passwords are stored as salted PBKDF2 hashes (see {@link org.kissweb.PasswordHash}).
 * Legacy plain-text and 64-character SHA-256 values are still accepted so pre-existing
 * accounts continue to work until their password is next changed.
 */
class Login {

    /**
     * Verify a candidate password against the stored value, accepting the current PBKDF2 hash format
     * as well as legacy plain-text and SHA-256 values.
     */
    private static boolean passwordMatches(String stored, String entered) {
        //  Single source of truth for password verification (PBKDF2 hash + legacy formats).
        return UserAdminService.verifyPassword(stored, entered)
    }

    /**
     * Validate a user's tenant, login name, and password.
     *
     * @param db database connection (switched to the tenant's schema on success)
     * @param user the login name
     * @param password the password
     * @param outjson  extra data sent back to the front-end
     * @return the new UserData, or null when the login is invalid
     */
    public static UserData login(Connection db, String user, String password, JSONObject outjson, ProcessServlet servlet) {
        JSONObject injson = ProcessServlet.getInjson()
        String company = injson != null && injson.has("company") ? injson.getString("company") : null
        if (company == null || company.trim().isEmpty()) {
            recordLoginError(db, company, user)
            return null
        }
        TenantInfo tenant = TenantRegistry.getByShortName(company)
        if (tenant == null || !tenant.isEnabled()) {
            recordLoginError(db, company, user)
            return null
        }
        TenantSchema.use(db, tenant.getTenantId())
        Record rec = db.fetchOne("select user_id, user_password from users where user_name = ? and user_active = 'Y'", user)
        if (rec == null) {
            recordLoginError(db, company, user)
            return null    //  invalid user
        }
        String pw = rec.getString("user_password")
        if (pw == null || !passwordMatches(pw, password)) {
            recordLoginError(db, company, user)
            return null
        }
        Integer userId = rec.getInt("user_id")
        UserData ud = UserCache.newUser(user, password, userId)
        ud.putUserData(LlmBaseConnectionPreparer.TENANT_ID_KEY, tenant.getTenantId())
        ud.putUserData("llmbase.tenantShortName", tenant.getShortName())
        //  Effective permissions (roles are per tenant); refreshed by checkLogin.
        Set<String> perms = PermissionService.loadEffectivePermissions(db, userId)
        ud.putUserData(Actor.PERMS_KEY, perms)
        outjson.put("tenantName", tenant.getName())
        outjson.put("permissions", new JSONArray(perms))
        return ud
    }

    /**
     * Re-validate a user against their tenant's users table.
     *
     * Users get re-validated about once every two minutes.  This assures that a user is logged out if their login
     * gets disabled (or their tenant is disabled) while they're in the system.
     *
     * @return true if the user is still valid, false if not
     */
    public static Boolean checkLogin(Connection db, UserData ud, ProcessServlet servlet) {
        String tenantId = (String) ud.getUserData(LlmBaseConnectionPreparer.TENANT_ID_KEY)
        if (tenantId == null)
            return false
        TenantInfo tenant = TenantRegistry.getById(tenantId)
        if (tenant == null || !tenant.isEnabled())
            return false
        TenantSchema.use(db, tenant.getTenantId())
        Record rec = db.fetchOne("select user_id, user_password from users where user_name = ? and user_active = 'Y'", ud.getUsername())
        if (rec == null)
            return false    //  invalid user
        String pw = rec.getString("user_password")
        if (pw == null)
            return false
        if (!passwordMatches(pw, ud.getPassword()))
            return false
        //  Refresh the permission set so role changes take effect within ~2 minutes.
        ud.putUserData(Actor.PERMS_KEY, PermissionService.loadEffectivePermissions(db, rec.getInt("user_id")))
        return true
    }

    /**
     * Best-effort record of a failed login attempt in admin.login_errors.
     */
    private static void recordLoginError(Connection db, String company, String user) {
        try {
            String shortName = company == null ? null : company.trim().toLowerCase()
            if (shortName != null && shortName.length() > 10)
                shortName = shortName.substring(0, 10)
            if (user != null && user.length() > 50)
                user = user.substring(0, 50)
            db.execute("insert into admin.login_errors (tenant_short_name, user_name) values (?, ?)", shortName, user)
            db.commit()
        } catch (Exception ignored) {
        }
    }
}
