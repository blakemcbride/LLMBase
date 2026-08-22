package com.llmbase.tenant;

import java.sql.SQLException;
import java.sql.Statement;

import org.kissweb.database.Connection;

/**
 * Switches a connection between database schemas.  The only schema names accepted are
 * tenant ids ({@link TenantId#isValid}) and the fixed control-plane names
 * <code>admin</code>, <code>master</code>, and <code>public</code> — so a schema name can never carry
 * SQL injection.
 */
public final class TenantSchema {

    private TenantSchema() {}

    /**
     * Point the connection at the given schema.  Uses the framework's
     * {@link Connection#setSchema(String)}, which also provides the cached per-schema
     * SchemaGraph used by QueryBuilder.
     * <br><br>
     * The switch is committed immediately: PostgreSQL's <code>SET search_path</code> is
     * transactional, so an uncommitted switch would be silently REVERTED by the first
     * rollback (for example a permission-denial audit path) — after which every
     * statement would hit the public schema.  Committing here makes the switch
     * durable for the connection regardless of later rollbacks.  Nothing meaningful
     * is pending at the call sites (request preparation, test setup), so the commit
     * is otherwise a no-op.
     */
    public static void use(Connection db, String schemaName) throws SQLException {
        db.setSchema(validated(schemaName));
        db.commit();
    }

    /**
     * Reset the connection to the public schema without any framework side work.
     * Safe to call on a connection that is about to be released to the pool: it rolls
     * back anything pending, sets the path, and commits just that change so the pool's
     * checkin rollback cannot undo it.
     */
    public static void reset(Connection db) {
        try {
            db.rollback();
        } catch (Exception ignored) {
        }
        try (Statement st = db.getSQLConnection().createStatement()) {
            st.execute("set search_path to public");
            db.commit();
        } catch (Exception ignored) {
        }
    }

    /**
     * Validate a schema name for safe unquoted use.
     */
    public static String validated(String schemaName) throws SQLException {
        if (schemaName == null)
            throw new SQLException("Schema name is null");
        if (TenantId.isValid(schemaName)  ||  "admin".equals(schemaName)
                ||  "master".equals(schemaName)  ||  "public".equals(schemaName))
            return schemaName;
        throw new SQLException("Invalid schema name: " + schemaName);
    }
}
