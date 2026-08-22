package com.llmbase;

import java.io.File;
import java.sql.DriverManager;
import java.sql.Statement;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;

import com.llmbase.db.SchemaMigrator;
import com.llmbase.llm.LlmClients;
import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantProvisioner;
import com.llmbase.tenant.TenantRegistry;
import com.llmbase.tenant.TenantSchema;

/**
 * Test database support.  Requires a local PostgreSQL role with CREATEDB (the
 * <code>postgres</code> superuser by default, matching <code>application.ini</code>).  On first
 * use the <code>llmbase_test</code> database is dropped, recreated, migrated (admin + master), and
 * two test tenants (t1, t2) are provisioned through the real {@link TenantProvisioner},
 * each seeded with the deterministic mock LLM settings (chat + embeddings — the system
 * requires both) so LLM-using code works offline.
 */
public final class TestDb {

    static final String HOST = "localhost";
    static final int PORT = 5432;
    static final String MGMT_DB = "postgres";    // connected to only to drop/create the test db
    static final String TEST_DB = "llmbase_test";
    static final String USER = "postgres";
    static final String PASSWORD = "postgres";

    private static boolean initialized = false;
    private static String tenant1Id;
    private static String tenant2Id;

    private TestDb() {}

    /**
     * One-time per-JVM setup: recreate, migrate, and populate the test database.
     */
    public static synchronized void init() {
        if (initialized)
            return;
        try {
            SchemaMigrator.setScriptRoot(findScriptRoot());

            //  Drop and recreate the test database (autocommit JDBC; CREATE/DROP DATABASE
            //  cannot run inside a transaction).
            try (java.sql.Connection mgmt = DriverManager.getConnection(
                    "jdbc:postgresql://" + HOST + ":" + PORT + "/" + MGMT_DB, USER, PASSWORD);
                 Statement st = mgmt.createStatement()) {
                st.execute("drop database if exists " + TEST_DB + " with (force)");
                st.execute("create database " + TEST_DB);
            }

            try (Connection db = connect()) {
                SchemaMigrator.migrate(db);
                TenantInfo t1 = TenantProvisioner.createTenant(db, "t1", "Test Tenant One", true);
                TenantInfo t2 = TenantProvisioner.createTenant(db, "t2", "Test Tenant Two", true);
                tenant1Id = t1.getTenantId();
                tenant2Id = t2.getTenantId();
                seedMockLlmSettings(db, tenant1Id);
                seedMockLlmSettings(db, tenant2Id);
            }
            initialized = true;
        } catch (Exception e) {
            throw new RuntimeException("LLMBase tests need a local PostgreSQL server on " + HOST + ":" + PORT +
                    " with role '" + USER + "' (password '" + PASSWORD + "', CREATEDB) and database '" + MGMT_DB +
                    "'.  Setup failed: " + e.getMessage(), e);
        }
    }

    /**
     * A fresh Kiss connection to the test database (public search_path).
     */
    public static Connection connect() throws Exception {
        return new Connection(Connection.ConnectionType.PostgreSQL, HOST, PORT, TEST_DB, USER, PASSWORD);
    }

    public static String tenant1() {
        init();
        return tenant1Id;
    }

    public static String tenant2() {
        init();
        return tenant2Id;
    }

    /**
     * Enter a tenant the way a real request does (the connection preparer): switch the
     * connection to its schema, set it current, and warm its LLM client cache.
     */
    public static void useTenant(Connection db, String tenantId) throws Exception {
        TenantSchema.use(db, tenantId);
        TenantInfo ti = TenantRegistry.getById(tenantId);
        TenantRegistry.setCurrent(ti);
        LlmClients.ensureLoaded(db, ti);
    }

    /**
     * (Re)insert a tenant's standard test LLM settings — the deterministic mocks for
     * chat and embeddings.  Used by init() for both tenants, and by tests that delete
     * the row to restore it for whoever runs next.  Runs in the tenant's schema.
     */
    public static void seedMockLlmSettings(Connection db, String tenantId) throws Exception {
        TenantSchema.use(db, tenantId);
        if (db.fetchOne("select id from llm_settings where id = 1") == null) {
            Record rec = db.newRecord("llm_settings");
            rec.set("id", 1);
            rec.set("provider", "mock");
            rec.set("embedding_provider", "mock");
            rec.set("external_allowed", "N");
            rec.addRecord();
            db.commit();
        }
        TenantSchema.reset(db);
        LlmClients.reset(tenantId);
    }

    /**
     * Locate <code>src/main/backend/scripts/llmbase/schema</code> from the test working
     * directory (walks up from CWD so tests work from the repo root or a subdirectory).
     */
    public static String findScriptRoot() {
        final String rel = "src/main/backend/scripts/llmbase/schema";
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        while (dir != null) {
            File candidate = new File(dir, rel);
            if (candidate.isDirectory())
                return candidate.getAbsolutePath();
            dir = dir.getParentFile();
        }
        throw new RuntimeException("Cannot locate " + rel + " from " + System.getProperty("user.dir"));
    }
}
