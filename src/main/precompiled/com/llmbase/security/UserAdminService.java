package com.llmbase.security;

import java.util.List;

import org.kissweb.PasswordHash;
import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

/**
 * Tenant user management: the <code>users</code> table plus role assignments, inside the
 * current tenant schema.  All mutations require {@link Permissions#USER_ADMIN} and are
 * audited.
 */
public class UserAdminService {

    /**
     * All users with their role names.
     */
    public static JSONArray listUsers(Connection db) throws Exception {
        JSONArray rows = new JSONArray();
        List<Record> users = db.fetchAll("select user_id, user_name, user_active from users order by user_name");
        for (Record u : users) {
            JSONObject row = new JSONObject();
            int userId = u.getInt("user_id");
            row.put("id", userId);
            row.put("userName", u.getString("user_name"));
            row.put("userActive", u.getString("user_active"));
            JSONArray roles = new JSONArray();
            for (Record r : PermissionService.rolesOf(db, userId))
                roles.put(r.getString("name"));
            row.put("roles", roles);
            rows.put(row);
        }
        return rows;
    }

    /**
     * Create a user with roles; returns the new user id.
     */
    public static int createUser(Connection db, String userName, String password, boolean active,
                                 List<String> roles, Actor actor) throws Exception {
        actor.require(db, Permissions.USER_ADMIN);
        if (userName == null  ||  userName.trim().isEmpty())
            throw new Exception("User name is required");
        if (password == null  ||  password.isEmpty())
            throw new Exception("Password is required");
        int userId = insertUser(db, userName.trim().toLowerCase(), password, active);
        PermissionService.setRoles(db, userId, roles);
        AuditService.success(db, actor, "user.create", "user", userId, userName + " roles=" + roles);
        return userId;
    }

    /**
     * Update a user's active flag and roles; when <code>newPassword</code> is non-empty the
     * password is reset.
     */
    public static void updateUser(Connection db, int userId, boolean active, String newPassword,
                                  List<String> roles, Actor actor) throws Exception {
        actor.require(db, Permissions.USER_ADMIN);
        Record rec = db.fetchOne("select * from users where user_id = ?", userId);
        if (rec == null)
            throw new Exception("User " + userId + " not found");
        rec.set("user_active", active ? "Y" : "N");
        if (newPassword != null  &&  !newPassword.isEmpty())
            rec.set("user_password", PasswordHash.hash(newPassword));
        rec.update();
        PermissionService.setRoles(db, userId, roles);
        AuditService.success(db, actor, "user.update", "user", userId,
                "active=" + (active ? "Y" : "N") + " roles=" + roles + (newPassword != null && !newPassword.isEmpty() ? " pw-reset" : ""));
    }

    /**
     * Delete a user (role assignments cascade).
     */
    public static void deleteUser(Connection db, int userId, Actor actor) throws Exception {
        actor.require(db, Permissions.USER_ADMIN);
        Record rec = db.fetchOne("select user_name from users where user_id = ?", userId);
        if (rec == null)
            throw new Exception("User " + userId + " not found");
        db.execute("delete from users where user_id = ?", userId);
        AuditService.success(db, actor, "user.delete", "user", userId, rec.getString("user_name"));
    }

    /**
     * Internal (not actor-checked): insert a user in the current schema.  Used by
     * seeding and tenant provisioning, whose callers hold the covering permission.
     */
    public static int insertUser(Connection db, String userName, String password, boolean active) throws Exception {
        Record rec = db.newRecord("users");
        rec.set("user_name", userName);
        rec.set("user_password", PasswordHash.hash(password));
        rec.set("user_active", active ? "Y" : "N");
        return ((Number) rec.addRecordAutoInc()).intValue();
    }

    /**
     * Self-service password change (not permission-checked; the caller proves identity by
     * supplying the correct current password).  Verifies <code>currentPassword</code> against the
     * stored value for <code>userName</code> in the current tenant schema and, on success, stores
     * <code>newPassword</code> as a fresh PBKDF2 hash.  Returns false when the user is
     * unknown/inactive or the current password does not match; the framework commits on success.
     */
    public static boolean changeOwnPassword(Connection db, String userName, String currentPassword, String newPassword) throws Exception {
        if (newPassword == null  ||  newPassword.isEmpty())
            throw new Exception("New password is required");
        Record rec = db.fetchOne("select * from users where user_name = ? and user_active = 'Y'", userName);
        if (rec == null)
            return false;
        if (!verifyPassword(rec.getString("user_password"), currentPassword))
            return false;
        rec.set("user_password", PasswordHash.hash(newPassword));
        rec.update();
        return true;
    }

    /**
     * Verify a candidate password against a stored value, accepting the current PBKDF2 hash
     * format as well as legacy plain-text and 64-character SHA-256 values.  Single source of
     * truth for password verification (also used by Login).
     */
    public static boolean verifyPassword(String stored, String entered) {
        if (stored == null  ||  entered == null)
            return false;
        if (PasswordHash.isHashed(stored))
            return PasswordHash.verify(entered, stored);
        if (stored.length() == 64)
            return stored.equalsIgnoreCase(sha256Hex(entered));
        return stored.equals(entered);
    }

    private static String sha256Hex(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                String h = Integer.toHexString(0xff & b);
                if (h.length() == 1)
                    sb.append('0');
                sb.append(h);
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Internal (not actor-checked): assign one role to a user in the current schema.
     */
    public static void assignRole(Connection db, int userId, String roleName) throws Exception {
        Record role = db.fetchOne("select id from llm_role where name = ?", roleName);
        if (role == null)
            throw new Exception("Unknown role: " + roleName);
        if (!db.exists("select 1 from llm_user_role where user_id = ? and role_id = ?", userId, role.getLong("id")))
            db.execute("insert into llm_user_role (user_id, role_id) values (?, ?)", userId, role.getLong("id"));
    }
}
