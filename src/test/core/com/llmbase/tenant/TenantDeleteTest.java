package com.llmbase.tenant;

import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.TestDb;
import com.llmbase.builder.BuildEngine;
import com.llmbase.data.DynamicDataService;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Total tenant deletion (owner requirement 2026-07-23): the schema and
 * everything it ever held vanish, along with the control-plane rows — and the
 * administration tenant can never be deleted, enforced at the engine level.
 */
class TenantDeleteTest {

    private static Connection db;

    private static Actor admin() {
        return new Actor("deleter", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        TenantRegistry.load(db);
    }

    @AfterAll
    static void teardown() throws Exception {
        if (db != null) {
            db.commit();
            db.close();
        }
    }

    private static boolean schemaExists(String schema) throws Exception {
        return db.fetchOne("select 1 x from information_schema.schemata where schema_name = ?",
                schema) != null;
    }

    @Test
    void deletionRemovesEverything() throws Exception {
        //  A tenant with real content: a built entity and a record.
        TenantInfo ti = TenantProvisioner.createTenant(db, "x1", "Doomed Co", true, "boss", "bosspw123");
        db.commit();
        String tid = ti.getTenantId();
        TenantSchema.use(db, tid);
        BuildEngine.applyInstruction(db, admin(), "victim entity", new JSONArray()
                .put(new JSONObject().put("op", "define_entity").put("name", "victim")
                        .put("fields", new JSONArray().put(new JSONObject()
                                .put("name", "name").put("type", "text")))));
        db.commit();
        DynamicDataService.save(db, admin(), "victim", null, new JSONObject().put("name", "gone soon"));
        db.commit();
        assertTrue(schemaExists(tid));

        TenantProvisioner.deleteTenant(db, tid);

        //  Schema, control-plane rows, registry entry: all gone.
        assertFalse(schemaExists(tid));
        assertFalse(db.exists("select 1 from admin.tenant where tenant_id = ?", tid));
        assertFalse(db.exists("select 1 from admin.organization where organization_id = ?",
                ti.getOrganizationId()));
        assertNull(TenantRegistry.getById(tid));
        assertNull(TenantRegistry.getByShortName("x1"));
    }

    @Test
    void sharedOrganizationsSurviveUntilTheirLastTenant() throws Exception {
        //  Two tenants under the SAME company name share one organization row.
        TenantInfo a = TenantProvisioner.createTenant(db, "x2", "Shared Org Co", true);
        TenantInfo b = TenantProvisioner.createTenant(db, "x3", "Shared Org Co", true);
        db.commit();
        assertEquals(a.getOrganizationId(), b.getOrganizationId());

        TenantProvisioner.deleteTenant(db, a.getTenantId());
        assertTrue(db.exists("select 1 from admin.organization where organization_id = ?",
                b.getOrganizationId()));

        TenantProvisioner.deleteTenant(db, b.getTenantId());
        assertFalse(db.exists("select 1 from admin.organization where organization_id = ?",
                b.getOrganizationId()));
    }

    @Test
    void theAdministrationTenantCanNeverBeDeleted() throws Exception {
        //  The admin tenant may not exist in the test database; create the
        //  guard's target the same way startup does.
        TenantProvisioner.ensureAdminTenant(db);
        db.commit();
        TenantInfo adminTenant = TenantRegistry.getByShortName(TenantProvisioner.ADMIN_SHORT_NAME);
        assertNotNull(adminTenant);
        Exception e = assertThrows(Exception.class,
                () -> TenantProvisioner.deleteTenant(db, adminTenant.getTenantId()));
        assertTrue(e.getMessage().contains("cannot be deleted"));
        assertTrue(schemaExists(adminTenant.getTenantId()));
    }

    @Test
    void unknownTenantsAreRejected() {
        Exception e = assertThrows(Exception.class,
                () -> TenantProvisioner.deleteTenant(db, "b0gus000000000000000000000000000000x"));
        assertTrue(e.getMessage().contains("Unknown tenant"));
    }
}
