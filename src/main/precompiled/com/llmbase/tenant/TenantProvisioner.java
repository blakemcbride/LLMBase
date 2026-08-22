package com.llmbase.tenant;

import java.sql.Statement;
import java.util.UUID;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;

import com.llmbase.db.SchemaMigrator;

/**
 * Creates new tenants: a fresh modified-UUID schema built by running the tenant-template
 * script stream (so a new tenant is born at the current schema version, identical in
 * shape to <code>master</code> — both derive from the same scripts), plus the
 * <code>admin.organization</code> / <code>admin.tenant</code> control-plane rows.
 * <br><br>
 * Note: a common alternative is to provision by dumping and renaming a master schema.  Here the
 * versioned scripts <b>are</b> the template definition, so provisioning simply runs them —
 * no shell, no pg_dump, works identically in tests.  <code>pg_dump --schema=&lt;tenant_id&gt;</code>
 * remains the tool for moving an existing tenant between database servers.
 */
public final class TenantProvisioner {

    private static final Logger logger = LogManager.getLogger(TenantProvisioner.class);

    /** Login short name of the special administration tenant. */
    public static final String ADMIN_SHORT_NAME = "admin";

    private TenantProvisioner() {}

    /**
     * Create a tenant: schema + control-plane rows.  Commits, and refreshes the
     * {@link TenantRegistry}.
     *
     * @param db        a connection to the application database
     * @param shortName the login short name (2-10 chars, lowercase letters/digits, unique)
     * @param name      the tenant's display name
     * @param enabled   whether the tenant can be logged into immediately
     * @return the new tenant
     */
    public static TenantInfo createTenant(Connection db, String shortName, String name, boolean enabled) throws Exception {
        if (shortName == null  ||  !shortName.matches("[a-z][a-z0-9]{1,9}"))
            throw new Exception("Invalid tenant short name (2-10 chars, lowercase letter first, letters/digits only): " + shortName);
        if (name == null  ||  name.trim().isEmpty())
            throw new Exception("Tenant name is required");
        if (db.exists("select tenant_id from admin.tenant where short_name = ?", shortName))
            throw new Exception("A tenant with short name '" + shortName + "' already exists");

        String tenantId = TenantId.generate();
        String organizationId = findOrCreateOrganization(db, name.trim());

        try (Statement st = db.getSQLConnection().createStatement()) {
            //  tenantId is server-generated, but validate anyway: no identifier
            //  reaches DDL unchecked.
            st.execute("create schema " + TenantSchema.validated(tenantId));
        }
        db.commit();
        SchemaMigrator.applyTenantStream(db, tenantId);

        Record rec = db.newRecord("admin.tenant");
        rec.set("tenant_id", tenantId);
        rec.set("organization_id", organizationId);
        rec.set("name", name.trim());
        rec.set("short_name", shortName);
        rec.set("enabled", enabled ? "Y" : "N");
        rec.set("external_file_root", tenantId);
        rec.addRecord();
        db.commit();

        TenantRegistry.load(db);
        return TenantRegistry.getById(tenantId);
    }

    /**
     * TOTALLY delete a tenant: its schema (and therefore every table, record,
     * user, memory, build log — everything it ever held) plus its control-plane
     * rows.  Irreversible; there is deliberately no soft variant here — that is
     * what disabling a tenant is for.  The administration tenant can never be
     * deleted (that would brick tenant administration itself) — enforced HERE,
     * at the lowest level, not just at the endpoint.  Sessions of the deleted
     * tenant's users die fail-closed: the connection preparer no longer resolves
     * their tenant, so every subsequent request aborts.
     */
    public static void deleteTenant(Connection db, String tenantId) throws Exception {
        TenantInfo ti = TenantRegistry.getById(tenantId);
        if (ti == null)
            throw new Exception("Unknown tenant: " + tenantId);
        if (ADMIN_SHORT_NAME.equals(ti.getShortName()))
            throw new Exception("The administration tenant cannot be deleted");
        TenantSchema.reset(db);
        try (Statement st = db.getSQLConnection().createStatement()) {
            st.execute("drop schema " + TenantSchema.validated(tenantId) + " cascade");
        }
        db.execute("delete from admin.tenant where tenant_id = ?", tenantId);
        //  The organization row goes too — unless another tenant still shares it.
        String organizationId = ti.getOrganizationId();
        if (organizationId != null
                &&  !db.exists("select 1 from admin.tenant where organization_id = ?", organizationId))
            db.execute("delete from admin.organization where organization_id = ?", organizationId);
        db.commit();
        TenantRegistry.load(db);
        com.llmbase.llm.LlmClients.reset(tenantId);
        com.llmbase.catalog.Catalog.forget(tenantId);
    }

    /**
     * Create a tenant along with its first user, who receives the <code>tenant_admin</code>
     * role.  The caller must be a user of the administration tenant (checked at the endpoint);
     * the connection is returned pointing at the public schema.
     */
    public static TenantInfo createTenant(Connection db, String shortName, String name, boolean enabled,
                                          String firstUserName, String firstUserPassword) throws Exception {
        if (firstUserName == null  ||  firstUserName.trim().isEmpty())
            throw new Exception("First user name is required");
        if (firstUserPassword == null  ||  firstUserPassword.isEmpty())
            throw new Exception("First user password is required");
        TenantInfo ti = createTenant(db, shortName, name, enabled);
        try (Statement st = db.getSQLConnection().createStatement()) {
            st.execute("set search_path to " + TenantSchema.validated(ti.getTenantId()));
        }
        int userId = com.llmbase.security.UserAdminService.insertUser(db, firstUserName.trim().toLowerCase(), firstUserPassword, true);
        com.llmbase.security.UserAdminService.assignRole(db, userId, "tenant_admin");
        db.commit();
        TenantSchema.reset(db);
        return ti;
    }

    /**
     * Ensure the special administration tenant (short name {@value #ADMIN_SHORT_NAME}) exists,
     * creating it on first startup if absent, and ensure its initial administrator login exists.
     * Idempotent and self-healing — never overwrites an existing tenant or user.  Called
     * unconditionally at startup (independent of dev seeding), so every deployment has an
     * administration tenant whose users administer the tenants.
     * <br><br>
     * The initial administrator's credentials come from <code>application.ini</code>
     * (<code>LlmBaseAdminUser</code> / <code>LlmBaseAdminPassword</code>).  When no password is
     * configured, the tenant is created but no login is — a warning is logged, and the login is
     * created once the password is set and the server restarted.
     */
    public static void ensureAdminTenant(Connection db) throws Exception {
        TenantInfo ti = TenantRegistry.getByShortName(ADMIN_SHORT_NAME);
        if (ti == null) {
            ti = createTenant(db, ADMIN_SHORT_NAME, "Administration", true);
            logger.info("Created the administration tenant (" + ti.getTenantId() + ")");
        }
        String adminUser = com.llmbase.Config.get().getAdminUser();
        String adminPassword = com.llmbase.Config.get().getAdminPassword();
        if (adminPassword == null  ||  adminPassword.isEmpty()) {
            logger.warn("Administration tenant has no login; set LlmBaseAdminUser / LlmBaseAdminPassword in application.ini and restart.");
            return;
        }
        try (Statement st = db.getSQLConnection().createStatement()) {
            st.execute("set search_path to " + TenantSchema.validated(ti.getTenantId()));
        }
        if (!db.exists("select user_id from users where user_name = ?", adminUser)) {
            int userId = com.llmbase.security.UserAdminService.insertUser(db, adminUser, adminPassword, true);
            com.llmbase.security.UserAdminService.assignRole(db, userId, "tenant_admin");
            logger.info("Created administration login '" + adminUser + "'");
        }
        db.commit();
        TenantSchema.reset(db);
    }

    private static String findOrCreateOrganization(Connection db, String name) throws Exception {
        Record existing = db.fetchOne("select organization_id from admin.organization where name = ?", name);
        if (existing != null)
            return existing.getString("organization_id").trim();
        String organizationId = UUID.randomUUID().toString();
        Record rec = db.newRecord("admin.organization");
        rec.set("organization_id", organizationId);
        rec.set("name", name);
        rec.addRecord();
        return organizationId;
    }
}
