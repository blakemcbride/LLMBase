package com.llmbase.security;

import java.util.Collections;
import java.util.Set;

import org.kissweb.database.Connection;
import org.kissweb.restServer.ProcessServlet;
import org.kissweb.restServer.UserData;

/**
 * The acting user of a request: username plus the effective permission set loaded at
 * login (and refreshed by <code>checkLogin</code>).  Every mutating engine method takes an
 * Actor and asserts the required permission — no mutating path bypasses authorization.
 */
public final class Actor {

    /** UserData key holding the session's effective permission set. */
    public static final String PERMS_KEY = "llmbase.perms";

    private final String username;
    private final Set<String> permissions;

    public Actor(String username, Set<String> permissions) {
        this.username = username;
        this.permissions = permissions == null ? Collections.emptySet() : permissions;
    }

    /**
     * Build the Actor for the current request from the authenticated session.
     */
    @SuppressWarnings("unchecked")
    public static Actor from(ProcessServlet servlet) {
        UserData ud = servlet.getUserData();
        if (ud == null)
            return new Actor("(anonymous)", Collections.emptySet());
        Set<String> perms = (Set<String>) ud.getUserData(PERMS_KEY);
        return new Actor(ud.getUsername(), perms);
    }

    public String getUsername() {
        return username;
    }

    public Set<String> getPermissions() {
        return Collections.unmodifiableSet(permissions);
    }

    public boolean has(String permission) {
        return permissions.contains(permission);
    }

    /**
     * Assert a permission; a denial is recorded in the audit trail and aborts the
     * operation.
     * <br><br>
     * A denied request is going to fail, and the framework rolls its transaction
     * back — which would erase the audit row too.  So the denial path first rolls
     * back any uncommitted work itself (matching the failed request's outcome
     * anyway), then records and commits just the audit row, then throws.
     */
    public void require(Connection db, String permission) throws Exception {
        if (has(permission))
            return;
        try {
            db.rollback();
        } catch (Exception ignored) {
        }
        AuditService.record(db, username, permission, null, null, null, "denied", null);
        try {
            db.commit();
        } catch (Exception ignored) {
        }
        throw new PermissionException(permission);
    }
}
