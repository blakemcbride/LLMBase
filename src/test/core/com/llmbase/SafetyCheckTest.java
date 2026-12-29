package com.llmbase;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.tenant.TenantSchema;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 23: the live production safety checklist — every spec item is present and
 * the dev-configuration warnings fire (mock provider, seeded dev tenants,
 * unacknowledged backups), while the always-on protections report ok.
 */
class SafetyCheckTest {

    private static Connection db;

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        TestDb.useTenant(db, TestDb.tenant1());
    }

    @AfterAll
    static void teardown() throws Exception {
        if (db != null) {
            db.commit();
            db.close();
        }
    }

    private static JSONObject item(JSONArray items, String name) {
        for (int i = 0; i < items.length(); i++)
            if (name.equals(items.getJSONObject(i).getString("item")))
                return items.getJSONObject(i);
        return null;
    }

    @Test
    void checklistCoversTheSpecAndFlagsDevConfiguration() {
        JSONObject result = SafetyCheck.run(db);
        JSONArray items = result.getJSONArray("items");

        //  Every checklist area is present.
        for (String name : new String[]{"Authentication enabled", "Permissions configured",
                "LLM provider configured", "Embeddings provider configured",
                "External LLM data sharing", "Audit logging enabled",
                "Dev tenant seeding", "Sensitive prompt logging", "Database backups"})
            assertNotNull(item(items, name), name);

        //  Always-on protections are ok.  (Authentication reflects the ini-loaded
        //  environment, which JUnit does not load — asserted live instead.)
        assertEquals("ok", item(items, "Audit logging enabled").getString("status"));
        assertEquals("ok", item(items, "External LLM data sharing").getString("status"));

        //  The dev configuration is correctly flagged, so the overall result warns.
        assertEquals("warn", item(items, "LLM provider configured").getString("status"));         // mock
        assertEquals("warn", item(items, "Embeddings provider configured").getString("status"));  // mock
        assertEquals("warn", item(items, "Database backups").getString("status"));                // unacknowledged
        assertFalse(result.getBoolean("ok"));
    }
}
