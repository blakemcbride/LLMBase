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
import com.llmbase.tenant.TenantSchema;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exact replay (LLMBase-Spec.md D-M2): an exported build script applied to a
 * fresh tenant reproduces the catalog IDENTICALLY — asserted with the
 * canonical catalog description — and the copy works.  No LLM involved.
 */
class ReplayTest {

    private static final String TEST_KEY = "0Xw0DBVLIYUYIVR1V+aFprxCLXBzKbLIRT0osYy3ROQ=";

    private static Connection db;
    private static String sourceId;
    private static String copyId;

    static Actor admin() {
        return new Actor("replayer", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        Config.setInstance(new Config(key ->
                "LlmBaseEncryptionKey".equals(key) ? TEST_KEY : null));
        TenantInfo source = TenantProvisioner.createTenant(db, "r1", "Replay Source", true);
        TenantInfo copy = TenantProvisioner.createTenant(db, "r2", "Replay Copy", true);
        db.commit();
        sourceId = source.getTenantId();
        copyId = copy.getTenantId();
        Catalog.reset();
    }

    @AfterAll
    static void teardown() throws Exception {
        Config.setInstance(null);
        if (db != null) {
            db.commit();
            db.close();
        }
    }

    private static JSONObject op(String kind) {
        JSONObject o = new JSONObject();
        o.put("op", kind);
        return o;
    }

    private static JSONObject field(String name, String type) {
        JSONObject f = new JSONObject();
        f.put("name", name);
        f.put("type", type);
        return f;
    }

    private static void apply(String text, JSONObject... ops) throws Exception {
        JSONArray arr = new JSONArray();
        for (JSONObject o : ops)
            arr.put(o);
        BuildEngine.applyInstruction(db, admin(), text, arr);
        db.commit();
    }

    @Test
    void exportedScriptReplaysIntoAnIdenticalWorkingCopy() throws Exception {
        //  Build the narrative app in the source tenant.
        TenantSchema.use(db, sourceId);
        apply("I have employees.",
                op("define_entity").put("name", "employee").put("fields", new JSONArray()
                        .put(field("name", "text").put("required", true))
                        .put(field("home_address", "text"))
                        .put(field("start_date", "date"))));
        apply("Store the SSN encrypted.",
                op("add_field").put("entity", "employee").put("field",
                        field("ssn", "text").put("encrypted", true)));
        apply("An employees form with a button.",
                op("define_form").put("name", "employees").put("entity", "employee"),
                op("add_nav_item").put("form", "employees"));
        apply("Track projects and assignments.",
                op("define_entity").put("name", "project").put("fields", new JSONArray()
                        .put(field("name", "text").put("required", true))),
                op("define_relationship").put("name", "employee_project")
                        .put("from", "employee").put("to", "project"));
        apply("Reorder the form.",
                op("reorder_form_fields").put("form", "employees").put("order", new JSONArray()
                        .put("name").put("start_date").put("home_address").put("ssn")));

        JSONObject script = ReplayService.exportScript(db, admin());
        assertEquals(1, script.getInt("formatVersion"));
        assertEquals(5, script.getJSONArray("instructions").length());
        String sourceCatalog = CatalogJson.describe(Catalog.get(db));

        //  Exact replay into the fresh copy.
        TenantSchema.use(db, copyId);
        int applied = ReplayService.applyScript(db, admin(), script);
        assertEquals(5, applied);
        String copyCatalog = CatalogJson.describe(Catalog.get(db));
        assertEquals(sourceCatalog, copyCatalog);

        //  The copy is a WORKING application, not just matching metadata.
        Actor actor = admin();
        long empId = DynamicDataService.save(db, actor, "employee", null, new JSONObject()
                .put("name", "Copy Person").put("ssn", "111-22-3333"));
        long projId = DynamicDataService.save(db, actor, "project", null, new JSONObject()
                .put("name", "Replayed Project"));
        db.commit();
        DynamicDataService.junctionSet(db, actor, "employee_project", empId,
                java.util.List.of(projId));
        db.commit();
        assertEquals("111-22-3333",
                DynamicDataService.get(db, actor, "employee", empId).getString("ssn"));
        assertEquals(1, DynamicDataService.junctionList(db, actor, "employee_project", empId).length());

        //  Replay refuses a tenant that has already been built in.
        BuildException e = assertThrows(BuildException.class,
                () -> ReplayService.applyScript(db, admin(), script));
        assertTrue(e.getMessage().contains("fresh application"));
        db.rollback();
    }
}
