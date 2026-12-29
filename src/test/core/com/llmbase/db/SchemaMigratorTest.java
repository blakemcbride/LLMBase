package com.llmbase.db;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;

import com.llmbase.TestDb;
import com.llmbase.tenant.TenantId;

import static org.junit.jupiter.api.Assertions.*;

class SchemaMigratorTest {

    private static Connection db;
    private static String realScriptRoot;

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        realScriptRoot = TestDb.findScriptRoot();
        db = TestDb.connect();
    }

    @AfterAll
    static void teardown() throws Exception {
        SchemaMigrator.setScriptRoot(realScriptRoot);
        if (db != null)
            db.close();
    }

    @Test
    void migrateIsIdempotent() throws Exception {
        SchemaMigrator.setScriptRoot(realScriptRoot);
        //  TestDb.init() already migrated; running again must apply nothing and not fail.
        SchemaMigrator.migrate(db);
        Integer masterVersion = SchemaMigrator.versions(db).get("master");
        SchemaMigrator.migrate(db);
        assertEquals(masterVersion, SchemaMigrator.versions(db).get("master"));
        assertTrue(masterVersion >= 1);
    }

    @Test
    void versionLogLivesInsideEachSchema() throws Exception {
        SchemaMigrator.setScriptRoot(realScriptRoot);
        Record rec = db.fetchOne("select max(version) mv from master.llm_schema_version");
        assertNotNull(rec.getInt("mv"));
        rec = db.fetchOne("select max(version) mv from admin.llm_schema_version");
        assertEquals(2, (int) rec.getInt("mv"));   // V001 baseline + V002 pgvector extension
    }

    @Test
    void tenantAtOlderVersionIsRolledForward() throws Exception {
        //  Simulate a tenant restored from an old backup: its schema sits at an
        //  older stream version and must be rolled forward to current, applying
        //  only the missing scripts.  (The real kernel stream has one version, so
        //  a synthetic two-version stream drives the scenario.)
        Path root = Files.createTempDirectory("llmbase-mig-roll");
        try {
            Path tenantDir = Files.createDirectories(root.resolve("tenant"));
            Files.write(tenantDir.resolve("V001__first.sql"),
                    "create table roll_a (x integer);".getBytes(StandardCharsets.UTF_8));
            Files.write(tenantDir.resolve("V002__second.sql"),
                    "create table roll_b (x integer);".getBytes(StandardCharsets.UTF_8));
            SchemaMigrator.setScriptRoot(root.toString());
            String oldTenant = TenantId.generate();
            rawExecute("create schema " + oldTenant);
            db.commit();
            SchemaMigrator.applyTenantStream(db, oldTenant, 1);
            assertEquals(1, currentVersion(oldTenant));
            assertFalse(tableExists(oldTenant, "roll_b"));

            //  Roll forward: only the missing script applies.
            SchemaMigrator.applyTenantStream(db, oldTenant);
            assertEquals(2, currentVersion(oldTenant));
            assertTrue(tableExists(oldTenant, "roll_a"));
            assertTrue(tableExists(oldTenant, "roll_b"));

            rawExecute("drop schema " + oldTenant + " cascade");
            db.commit();
        } finally {
            SchemaMigrator.setScriptRoot(realScriptRoot);
        }
    }

    @Test
    void groovyScriptsAreSupported() throws Exception {
        Path root = Files.createTempDirectory("llmbase-mig-groovy");
        try {
            Path tenantDir = Files.createDirectories(root.resolve("tenant"));
            Files.write(tenantDir.resolve("V001__table.sql"),
                    "create table tst (x integer);".getBytes(StandardCharsets.UTF_8));
            Files.write(tenantDir.resolve("V002__fill.groovy"),
                    ("import org.kissweb.database.Connection\n" +
                     "class V002Fill {\n" +
                     "    static void migrate(Connection db) {\n" +
                     "        db.execute(\"insert into tst (x) values (7)\")\n" +
                     "    }\n" +
                     "}\n").getBytes(StandardCharsets.UTF_8));
            SchemaMigrator.setScriptRoot(root.toString());
            String scratch = TenantId.generate();
            rawExecute("create schema " + scratch);
            db.commit();
            SchemaMigrator.applyTenantStream(db, scratch);
            Record rec = db.fetchOne("select x from " + scratch + ".tst");
            assertEquals(7, (int) rec.getInt("x"));
            assertEquals(2, currentVersion(scratch));
            rawExecute("drop schema " + scratch + " cascade");
            db.commit();
        } finally {
            SchemaMigrator.setScriptRoot(realScriptRoot);
        }
    }

    @Test
    void gapsAndDuplicatesAreRejected() throws Exception {
        Path root = Files.createTempDirectory("llmbase-mig-gap");
        try {
            Path tenantDir = Files.createDirectories(root.resolve("tenant"));
            Files.write(tenantDir.resolve("V001__a.sql"), "select 1;".getBytes(StandardCharsets.UTF_8));
            Files.write(tenantDir.resolve("V003__c.sql"), "select 1;".getBytes(StandardCharsets.UTF_8));
            SchemaMigrator.setScriptRoot(root.toString());
            String scratch = TenantId.generate();
            rawExecute("create schema " + scratch);
            db.commit();
            Exception e = assertThrows(Exception.class, () -> SchemaMigrator.applyTenantStream(db, scratch));
            assertTrue(e.getMessage().contains("Gap"));

            Files.write(tenantDir.resolve("V002__b.sql"), "select 1;".getBytes(StandardCharsets.UTF_8));
            Files.write(tenantDir.resolve("V002__dup.sql"), "select 1;".getBytes(StandardCharsets.UTF_8));
            Exception e2 = assertThrows(Exception.class, () -> SchemaMigrator.applyTenantStream(db, scratch));
            assertTrue(e2.getMessage().contains("Duplicate")  ||  e2.getMessage().contains("Gap"));
            rawExecute("drop schema " + scratch + " cascade");
            db.commit();
        } finally {
            SchemaMigrator.setScriptRoot(realScriptRoot);
        }
    }

    @Test
    void missingOrEmptyScriptStreamIsRejected() throws Exception {
        Path root = Files.createTempDirectory("llmbase-mig-missing");
        try {
            SchemaMigrator.setScriptRoot(root.toString());
            String scratch = TenantId.generate();
            rawExecute("create schema " + scratch);
            db.commit();

            //  No tenant/ directory at all — a misresolved script root must abort,
            //  never silently apply an empty stream.
            Exception e = assertThrows(Exception.class, () -> SchemaMigrator.applyTenantStream(db, scratch));
            assertTrue(e.getMessage().contains("not found"));
            //  Nothing was created in the schema — not even the version table.
            assertFalse(tableExists(scratch, "llm_schema_version"));

            //  Directory exists but holds no scripts — equally fatal.
            Files.createDirectories(root.resolve("tenant"));
            Exception e2 = assertThrows(Exception.class, () -> SchemaMigrator.applyTenantStream(db, scratch));
            assertTrue(e2.getMessage().contains("No schema scripts"));

            //  migrate() must refuse before creating or touching anything.
            Exception e3 = assertThrows(Exception.class, () -> SchemaMigrator.migrate(db));
            assertTrue(e3.getMessage().contains("No schema scripts")  ||  e3.getMessage().contains("not found"));

            rawExecute("drop schema " + scratch + " cascade");
            db.commit();
        } finally {
            SchemaMigrator.setScriptRoot(realScriptRoot);
        }
    }

    private static void rawExecute(String sql) throws Exception {
        try (java.sql.Statement st = db.getSQLConnection().createStatement()) {
            st.execute(sql);
        }
    }

    private static int currentVersion(String schema) throws Exception {
        Record rec = db.fetchOne("select max(version) mv from " + schema + ".llm_schema_version");
        Integer mv = rec.getInt("mv");
        return mv == null ? 0 : mv;
    }

    private static boolean tableExists(String schema, String table) throws Exception {
        return db.fetchOne("select 1 x from information_schema.tables where table_schema = ? and table_name = ?",
                schema, table) != null;
    }
}
