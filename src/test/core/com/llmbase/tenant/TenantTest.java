package com.llmbase.tenant;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;

import com.llmbase.TestDb;
import com.llmbase.memory.MemoryService;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;

import static org.junit.jupiter.api.Assertions.*;

class TenantTest {

    private static Connection db;

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
    }

    @AfterAll
    static void teardown() throws Exception {
        if (db != null)
            db.close();
    }

    @Test
    void tenantIdsAreValidSchemaNames() {
        for (int i = 0; i < 50; i++) {
            String id = TenantId.generate();
            assertTrue(TenantId.isValid(id), id);
            assertEquals(36, id.length());
        }
        assertFalse(TenantId.isValid("public"));
        assertFalse(TenantId.isValid("bad;drop table x"));
        assertFalse(TenantId.isValid(null));
    }

    @Test
    void provisionedTenantMatchesMasterShape() throws Exception {
        String t1 = TestDb.tenant1();
        Record masterCount = db.fetchOne(
                "select count(*) n from information_schema.tables where table_schema = 'master'");
        Record tenantCount = db.fetchOne(
                "select count(*) n from information_schema.tables where table_schema = ?", t1);
        assertEquals((long) masterCount.getLong("n"), (long) tenantCount.getLong("n"));
        //  Born at the current schema version.
        Record mv = db.fetchOne("select max(version) mv from " + t1 + ".llm_schema_version");
        Record mmv = db.fetchOne("select max(version) mv from master.llm_schema_version");
        assertEquals((int) mmv.getInt("mv"), (int) mv.getInt("mv"));
    }

    @Test
    void registryResolvesTenants() throws Exception {
        TenantRegistry.load(db);
        TenantInfo t1 = TenantRegistry.getByShortName("t1");
        assertNotNull(t1);
        assertTrue(t1.isEnabled());
        assertEquals(t1.getTenantId(), TenantRegistry.getById(t1.getTenantId()).getTenantId());
        assertNull(TenantRegistry.getByShortName("nosuch"));
        //  Case-insensitive short-name lookup (login lowercases anyway).
        assertNotNull(TenantRegistry.getByShortName("T1"));
    }

    @Test
    void duplicateShortNameIsRejected() throws Exception {
        Exception e = assertThrows(Exception.class,
                () -> TenantProvisioner.createTenant(db, "t1", "Duplicate", true));
        assertTrue(e.getMessage().contains("already exists"));
        db.rollback();
    }

    @Test
    void tenantsAreIsolated_sameConnectionSwitching() throws Exception {
        String t1 = TestDb.tenant1();
        String t2 = TestDb.tenant2();
        Actor writer = new Actor("t", java.util.Set.of(Permissions.WRITE));

        //  Insert in tenant 1.
        TenantSchema.use(db, t1);
        long memoryId = MemoryService.remember(db, writer, "tenant", "isolation_probe", "t1 secret");
        db.commit();
        assertTrue(memoryId > 0);

        //  The same pooled connection, switched to tenant 2, must see none of it —
        //  two sequential requests on one physical connection land in the right schemas.
        TenantSchema.use(db, t2);
        Record rec = db.fetchOne("select count(*) n from llm_memory where mem_key = ?", "isolation_probe");
        assertEquals(0L, (long) rec.getLong("n"));

        //  And tenant 2's own writes are invisible to tenant 1.
        MemoryService.remember(db, writer, "tenant", "t2_only", "t2 secret");
        db.commit();
        TenantSchema.use(db, t1);
        rec = db.fetchOne("select count(*) n from llm_memory where mem_key = ?", "t2_only");
        assertEquals(0L, (long) rec.getLong("n"));
        rec = db.fetchOne("select count(*) n from llm_memory where mem_key = ?", "isolation_probe");
        assertEquals(1L, (long) rec.getLong("n"));
    }

    @Test
    void resetLeavesConnectionOnPublicSchema() throws Exception {
        TestDb.useTenant(db, TestDb.tenant1());
        TenantSchema.reset(db);
        //  After reset, tenant tables are not reachable (public holds none).
        assertNull(db.fetchOne("select 1 x from information_schema.tables " +
                "where table_schema = current_schema() and table_name = 'llm_memory'"));
    }
}
