package com.llmbase.security;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;

/**
 * Roles and permissions, stored inside each tenant schema (<code>llm_role</code>,
 * <code>llm_user_role</code>, <code>llm_role_permission</code>) — per-tenant structurally.
 * The effective permission set is loaded at login and refreshed by
 * <code>checkLogin</code>, so role changes take effect within about two minutes.
 */
public class PermissionService {

    /**
     * The union of permissions granted through the user's roles.
     */
    public static Set<String> loadEffectivePermissions(Connection db, int userId) throws Exception {
        HashSet<String> perms = new HashSet<>();
        List<Record> recs = db.fetchAll(
                "select rp.permission from llm_user_role ur " +
                "join llm_role_permission rp on rp.role_id = ur.role_id " +
                "where ur.user_id = ?", userId);
        for (Record rec : recs)
            perms.add(rec.getString("permission"));
        return perms;
    }

    /** All roles defined in the tenant. */
    public static List<Record> listRoles(Connection db) throws Exception {
        return db.fetchAll("select * from llm_role order by name");
    }

    /** The names of a user's roles. */
    public static List<Record> rolesOf(Connection db, int userId) throws Exception {
        return db.fetchAll("select r.id, r.name from llm_user_role ur join llm_role r on r.id = ur.role_id " +
                "where ur.user_id = ? order by r.name", userId);
    }

    /**
     * Replace a user's role assignments (audited by the caller).
     */
    public static void setRoles(Connection db, int userId, List<String> roleNames) throws Exception {
        db.execute("delete from llm_user_role where user_id = ?", userId);
        for (String name : roleNames) {
            Record role = db.fetchOne("select id from llm_role where name = ?", name);
            if (role == null)
                throw new Exception("Unknown role: " + name);
            db.execute("insert into llm_user_role (user_id, role_id) values (?, ?)", userId, role.getLong("id"));
        }
    }

    /**
     * Grant one permission to a role (idempotent).  Used to give the admin tenant's
     * tenant_admin role the tenant-provisioning permission.
     */
    public static void grantToRole(Connection db, String roleName, String permission) throws Exception {
        Record role = db.fetchOne("select id from llm_role where name = ?", roleName);
        if (role == null)
            throw new Exception("Unknown role: " + roleName);
        if (!db.exists("select 1 from llm_role_permission where role_id = ? and permission = ?",
                role.getLong("id"), permission))
            db.execute("insert into llm_role_permission (role_id, permission) values (?, ?)",
                    role.getLong("id"), permission);
    }
}
