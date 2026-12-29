package com.llmbase.data;

import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.Config;
import com.llmbase.TestDb;
import com.llmbase.builder.BuildEngine;
import com.llmbase.catalog.Catalog;
import com.llmbase.security.Actor;
import com.llmbase.security.PermissionException;
import com.llmbase.security.Permissions;
import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantProvisioner;
import com.llmbase.tenant.TenantSchema;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The generic data service: catalog-driven CRUD with validation, coercion,
 * search, encryption exclusion, and permissions — one service for every built
 * entity, no per-entity code.
 */
class DynamicDataServiceTest {

    private static final String TEST_KEY = "u9tYFTIYcS0nZuUvvS3v4B0okKAmVGYbF6MOO2yjWkw=";

    private static Connection db;

    private static Actor writer() {
        return new Actor("dd_writer", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        Config.setInstance(new Config(key ->
                "LlmBaseEncryptionKey".equals(key) ? TEST_KEY : null));
        TenantInfo ti = TenantProvisioner.createTenant(db, "d1", "Data Test Tenant", true);
        db.commit();
        TenantSchema.use(db, ti.getTenantId());
        Catalog.reset();

        //  One entity exercising every type family.
        JSONObject entity = new JSONObject();
        entity.put("op", "define_entity");
        entity.put("name", "gadget");
        JSONArray fields = new JSONArray()
                .put(f("title", "text").put("required", true))
                .put(f("notes", "longtext"))
                .put(f("quantity", "integer"))
                .put(f("price", "money"))
                .put(f("weight", "decimal"))
                .put(f("bought", "date"))
                .put(f("alarm", "time"))
                .put(f("in_stock", "boolean"))
                .put(f("secret_code", "text").put("encrypted", true));
        entity.put("fields", fields);
        BuildEngine.applyInstruction(db, writer(), "gadget entity", new JSONArray().put(entity));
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

    private static JSONObject f(String name, String type) {
        JSONObject j = new JSONObject();
        j.put("name", name);
        j.put("type", type);
        return j;
    }

    @Test
    void typesCoerceAndRoundTrip() throws Exception {
        Actor actor = writer();
        long id = DynamicDataService.save(db, actor, "gadget", null, new JSONObject()
                .put("title", "Widget")
                .put("quantity", "42")            // numeric string coerces
                .put("price", "19.999")           // rounds HALF_UP to 2 places
                .put("weight", 1.5)
                .put("bought", 20260715)
                .put("alarm", 1430)
                .put("in_stock", "yes")
                .put("secret_code", "open-sesame"));
        db.commit();
        JSONObject row = DynamicDataService.get(db, actor, "gadget", id);
        assertEquals(42, (int) row.getInt("quantity"));
        assertEquals(20.00, row.getDouble("price"), 0.0001);
        assertEquals(20260715, (int) row.getInt("bought"));
        assertEquals(1430, (int) row.getInt("alarm"));
        assertTrue(row.getBoolean("in_stock"));
        assertEquals("open-sesame", row.getString("secret_code"));
    }

    @Test
    void requiredAndUnknownFieldsAreEnforced() throws Exception {
        Actor actor = writer();
        Exception e = assertThrows(Exception.class, () ->
                DynamicDataService.save(db, actor, "gadget", null, new JSONObject()
                        .put("notes", "no title")));
        assertTrue(e.getMessage().contains("'Title' is required"));
        db.rollback();

        e = assertThrows(Exception.class, () ->
                DynamicDataService.save(db, actor, "gadget", null, new JSONObject()
                        .put("title", "x").put("hacker_column", "boo")));
        assertTrue(e.getMessage().contains("not a field"));
        db.rollback();

        //  Update: a required field cannot be blanked.
        long id = DynamicDataService.save(db, actor, "gadget", null,
                new JSONObject().put("title", "keep me"));
        db.commit();
        e = assertThrows(Exception.class, () ->
                DynamicDataService.save(db, actor, "gadget", id, new JSONObject().put("title", "")));
        assertTrue(e.getMessage().contains("'Title' is required"));
        db.rollback();
    }

    @Test
    void searchCoversTextButNeverEncryptedFields() throws Exception {
        Actor actor = writer();
        DynamicDataService.save(db, actor, "gadget", null, new JSONObject()
                .put("title", "SearchTarget Alpha")
                .put("notes", "the quick brown fox")
                .put("secret_code", "FindMeNot"));
        db.commit();

        assertTrue(containsTitle(DynamicDataService.list(db, actor, "gadget", "quick brown"),
                "SearchTarget Alpha"));
        assertTrue(containsTitle(DynamicDataService.list(db, actor, "gadget", "searchtarget"),
                "SearchTarget Alpha"));
        //  The encrypted value is invisible to search — by plaintext or otherwise.
        assertFalse(containsTitle(DynamicDataService.list(db, actor, "gadget", "FindMeNot"),
                "SearchTarget Alpha"));
    }

    @Test
    void updatesTouchOnlyProvidedFieldsAndStampUpdatedAt() throws Exception {
        Actor actor = writer();
        long id = DynamicDataService.save(db, actor, "gadget", null, new JSONObject()
                .put("title", "Original").put("quantity", 7));
        db.commit();
        DynamicDataService.save(db, actor, "gadget", id, new JSONObject().put("quantity", 8));
        db.commit();
        JSONObject row = DynamicDataService.get(db, actor, "gadget", id);
        assertEquals("Original", row.getString("title"));
        assertEquals(8, (int) row.getInt("quantity"));
        assertFalse(row.isNull("updated_at"));
        //  The mutation trail is audited without values.
        assertTrue(db.exists("select 1 from llm_audit where action = 'app.gadget.update' "
                + "and args_summary = 'quantity'"));
    }

    @Test
    void deleteRemovesTheRecord() throws Exception {
        Actor actor = writer();
        long id = DynamicDataService.save(db, actor, "gadget", null,
                new JSONObject().put("title", "doomed"));
        db.commit();
        DynamicDataService.delete(db, actor, "gadget", id);
        db.commit();
        assertNull(DynamicDataService.get(db, actor, "gadget", id));
        assertTrue(db.exists("select 1 from llm_audit where action = 'app.gadget.delete'"));
    }

    @Test
    void permissionsGateReadsAndWrites() throws Exception {
        Actor nobody = new Actor("dd_nobody", Set.of());
        assertThrows(PermissionException.class,
                () -> DynamicDataService.list(db, nobody, "gadget", null));
        db.rollback();
        Actor readonly = new Actor("dd_readonly", Set.of(Permissions.READ));
        assertThrows(PermissionException.class,
                () -> DynamicDataService.save(db, readonly, "gadget", null,
                        new JSONObject().put("title", "nope")));
        db.rollback();
        assertFalse(db.exists("select 1 from d_gadget where title = 'nope'"));
        //  Reading works with read alone.
        DynamicDataService.list(db, readonly, "gadget", null);
    }

    @Test
    void unknownEntitiesAreRejected() throws Exception {
        Actor actor = writer();
        Exception e = assertThrows(Exception.class,
                () -> DynamicDataService.list(db, actor, "no_such_thing", null));
        assertTrue(e.getMessage().contains("Unknown entity"));
        e = assertThrows(Exception.class,
                () -> DynamicDataService.junctionList(db, actor, "no_such_rel", 1));
        assertTrue(e.getMessage().contains("Unknown relationship"));
    }

    private static boolean containsTitle(JSONArray rows, String title) {
        for (int i = 0; i < rows.length(); i++)
            if (title.equals(rows.getJSONObject(i).getString("title")))
                return true;
        return false;
    }
}
