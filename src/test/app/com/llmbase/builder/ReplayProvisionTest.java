package com.llmbase.builder;

import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.Config;
import com.llmbase.TestDb;
import com.llmbase.catalog.Catalog;
import com.llmbase.catalog.CatalogJson;
import com.llmbase.data.DynamicDataService;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;
import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantProvisioner;
import com.llmbase.tenant.TenantRegistry;
import com.llmbase.tenant.TenantSchema;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tenant-from-script provisioning (LLMBase-Spec.md M7): a source application
 * built by ENGLISH through the builder, exported, and provisioned into fresh
 * tenants — exactly (identical catalog) and by reinterpretation (the English
 * recompiled; identical here because the mock is deterministic).  A failing
 * script removes the half-provisioned tenant entirely.
 */
class ReplayProvisionTest {

    private static final String TEST_KEY = "yE3lJXNSNPBAeXybX2feW/vJz8DBLguqLYVXQ4T4Rls=";

    private static Connection db;
    private static String sourceId;

    private static Actor admin() {
        return new Actor("prov", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        Config.setInstance(new Config(key ->
                "LlmBaseEncryptionKey".equals(key) ? TEST_KEY : null));
        //  The source tenant carries mock LLM settings: the builder compiles
        //  its English, and reinterpret replay recompiles it.
        TenantInfo ti = TenantProvisioner.createTenant(db, "m3", "Provision Source", true);
        db.commit();
        TenantRegistry.load(db);
        TestDb.seedMockLlmSettings(db, ti.getTenantId());
        TestDb.useTenant(db, ti.getTenantId());
        sourceId = ti.getTenantId();
        Catalog.reset();

        //  Build the source application from English.
        say("I have couriers. With these couriers, I keep their name, home address, and start date.");
        say("I also store the courier's badge number. That number must be encrypted.");
        say("I need an input form for these couriers. Add a button to get to the form.");
    }

    private static void say(String instruction) throws Exception {
        JSONObject plan = BuilderService.propose(db, admin(), instruction);
        BuildEngine.applyInstruction(db, admin(), instruction, plan.getJSONArray("ops"));
        db.commit();
    }

    @AfterAll
    static void teardown() throws Exception {
        Config.setInstance(null);
        if (db != null) {
            db.commit();
            db.close();
        }
    }

    @Test
    void exactAndReinterpretProvisioningBothYieldWorkingTenants() throws Exception {
        TenantSchema.use(db, sourceId);
        JSONObject script = ReplayService.exportScript(db, admin());
        String sourceCatalog = CatalogJson.describe(Catalog.get(db));

        //  EXACT: identical catalog, working app, first user in place.
        TenantInfo exact = ReplayService.provisionTenant(db, admin(), "p1", "Exact Copy",
                "boss1", "bosspw111", script, "exact");
        TenantSchema.use(db, exact.getTenantId());
        assertEquals(sourceCatalog, CatalogJson.describe(Catalog.get(db)));
        assertTrue(db.exists("select 1 from users where user_name = 'boss1'"));
        long id = DynamicDataService.save(db, admin(), "courier", null, new JSONObject()
                .put("name", "Exact Rider").put("badge_number", "B-100"));
        db.commit();
        assertEquals("B-100", DynamicDataService.get(db, admin(), "courier", id)
                .getString("badge_number"));

        //  REINTERPRET: the English recompiles (deterministic mock → identical).
        TenantSchema.use(db, sourceId);   // registry current stays the mock tenant
        TenantInfo reint = ReplayService.provisionTenant(db, admin(), "p2", "Reinterpreted Copy",
                "boss2", "bosspw222", script, "reinterpret");
        TenantSchema.use(db, reint.getTenantId());
        assertEquals(sourceCatalog, CatalogJson.describe(Catalog.get(db)));

        TenantSchema.use(db, sourceId);
    }

    @Test
    void aFailingScriptRemovesTheTenantEntirely() throws Exception {
        JSONObject bad = new JSONObject();
        bad.put("formatVersion", 1);
        JSONArray instructions = new JSONArray();
        instructions.put(new JSONObject()
                .put("seq", 1)
                .put("instruction", "add a field to a ghost")
                .put("ops", new JSONArray().put(new JSONObject()
                        .put("op", "add_field").put("entity", "ghost")
                        .put("field", new JSONObject().put("name", "x").put("type", "text")))));
        bad.put("instructions", instructions);

        TenantSchema.use(db, sourceId);
        assertThrows(Exception.class, () -> ReplayService.provisionTenant(db, admin(),
                "p3", "Doomed", "boss3", "bosspw333", bad, "exact"));

        //  Gone from the control plane, the registry, and the database.
        assertFalse(db.exists("select 1 from admin.tenant where short_name = 'p3'"));
        assertNull(TenantRegistry.getByShortName("p3"));
        assertFalse(db.exists("select 1 from information_schema.schemata "
                + "where schema_name in (select tenant_id from admin.tenant where short_name = 'p3')"));
        TenantSchema.use(db, sourceId);
    }
}
