package com.llmbase.tenant;

import java.sql.Statement;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;

import com.llmbase.Config;
import com.llmbase.security.UserAdminService;

/**
 * Development seeding, gated by <code>LlmBaseSeedDevTenants</code> (default false — never runs
 * unless explicitly enabled in <code>application.ini</code>; must be off in production, see the
 * production safety checklist).
 * <br><br>
 * Ensures the <code>demo</code> tenant exists, with a login user <code>kiss</code> /
 * <code>password</code> holding the <code>tenant_admin</code> role.  The administration tenant
 * (<code>admin</code>) is created unconditionally at startup by
 * {@link TenantProvisioner#ensureAdminTenant}, not here.
 */
public final class Seeder {

    private static final Logger logger = LogManager.getLogger(Seeder.class);

    private Seeder() {}

    public static void ensure(Connection db) throws Exception {
        if (!Config.get().isSeedDevTenants())
            return;
        //  The administration tenant is created unconditionally at startup
        //  (TenantProvisioner.ensureAdminTenant); dev seeding adds the demo tenant and
        //  ensures the dev login user 'kiss' exists in both tenants (the browser test
        //  suite logs into each) — a recreated dev database gets them all back.
        ensureTenant(db, "demo", "Demo");
        ensureTenant(db, "admin", "Administration");
    }

    private static void ensureTenant(Connection db, String shortName, String name) throws Exception {
        TenantInfo ti = TenantRegistry.getByShortName(shortName);
        if (ti == null) {
            ti = TenantProvisioner.createTenant(db, shortName, name, true);
            logger.info("Seeded dev tenant '" + shortName + "' (" + ti.getTenantId() + ")");
        }
        useSchema(db, ti.getTenantId());
        Record existing = db.fetchOne("select user_id from users where user_name = 'kiss'");
        int userId;
        if (existing == null) {
            userId = UserAdminService.insertUser(db, "kiss", "password", true);
            logger.info("Seeded dev user 'kiss' in tenant '" + shortName + "'");
        } else
            userId = existing.getInt("user_id");
        UserAdminService.assignRole(db, userId, "tenant_admin");
        //  Seed the tenant's LLM settings with the deterministic offline mocks (chat and
        //  embeddings — the system requires both) so a fresh dev database works with no
        //  LLM server; administrators pick real providers on the LLM Settings screen.
        //  Never overwrites a saved choice.
        Record llm = db.fetchOne("select id from llm_settings where id = 1");
        if (llm == null) {
            Record rec = db.newRecord("llm_settings");
            rec.set("id", 1);
            rec.set("provider", "mock");
            rec.set("embedding_provider", "mock");
            rec.set("external_allowed", "N");
            rec.addRecord();
            logger.info("Seeded dev tenant '" + shortName + "' LLM settings (mock chat + mock embeddings)");
        }
        db.commit();
        TenantSchema.reset(db);
    }

    private static void useSchema(Connection db, String tenantId) throws Exception {
        try (Statement st = db.getSQLConnection().createStatement()) {
            st.execute("set search_path to " + TenantSchema.validated(tenantId));
        }
    }
}
