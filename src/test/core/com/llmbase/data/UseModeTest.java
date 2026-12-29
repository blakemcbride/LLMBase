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
import com.llmbase.agent.AgentOrchestrator;
import com.llmbase.builder.BuildEngine;
import com.llmbase.catalog.Catalog;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;
import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantProvisioner;
import com.llmbase.tenant.TenantRegistry;
import com.llmbase.tool.ToolContext;
import com.llmbase.tool.ToolRegistry;
import com.llmbase.tool.ToolResult;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Use mode over the BUILT application (LLMBase-Spec.md M9): "Add a courier
 * named Bob" works conversationally through catalog-generated app.* tools —
 * validated, permission-checked, recorded, audited — and record values
 * (encrypted fields above all) never ride back into the LLM context.
 */
class UseModeTest {

    private static final String TEST_KEY = "S6mUURW9AaBAaVXtnVIkejUJnO9raaEZLIQL5w4wg1U=";

    private static Connection db;

    private static Actor user() {
        return new Actor("useuser", Set.of(Permissions.READ, Permissions.WRITE));
    }

    private static Actor admin() {
        return new Actor("useadmin", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        Config.setInstance(new Config(key ->
                "LlmBaseEncryptionKey".equals(key) ? TEST_KEY : null));
        TenantInfo ti = TenantProvisioner.createTenant(db, "m4", "Use Mode Tenant", true);
        db.commit();
        TenantRegistry.load(db);
        TestDb.seedMockLlmSettings(db, ti.getTenantId());
        TestDb.useTenant(db, ti.getTenantId());
        Catalog.reset();

        //  A built app: couriers with a required name and an encrypted badge.
        JSONArray ops = new JSONArray()
                .put(new JSONObject().put("op", "define_entity").put("name", "courier")
                        .put("fields", new JSONArray()
                                .put(new JSONObject().put("name", "name").put("type", "text")
                                        .put("required", true))
                                .put(new JSONObject().put("name", "badge").put("type", "text")
                                        .put("encrypted", true))))
                .put(new JSONObject().put("op", "define_form").put("name", "couriers")
                        .put("entity", "courier"));
        BuildEngine.applyInstruction(db, admin(), "couriers", ops);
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
    void conversationalCreateAndList() throws Exception {
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user(), "Add a courier named Bob Swift.");
        db.commit();
        assertTrue(r.getString("answer").contains("Added Courier \"Bob Swift\""), r.getString("answer"));
        //  Evidence carries the record and its form for navigation.
        JSONObject evidence = r.getJSONArray("evidence").getJSONObject(0);
        assertEquals("record", evidence.getString("type"));
        assertEquals("couriers", evidence.getString("form"));
        assertTrue(db.exists("select 1 from d_courier where name = 'Bob Swift'"));
        //  Through the tool path: recorded and audited like every action.
        assertTrue(db.exists("select 1 from llm_tool_call where tool_name = 'app.courier.create' "
                + "and status = 'ok'"));

        AgentOrchestrator.handleUserMessage(db, user(), "Add a courier named Ann Trip.");
        db.commit();
        JSONObject list = AgentOrchestrator.handleUserMessage(db, user(), "List the couriers.");
        db.commit();
        assertTrue(list.getString("answer").contains("Bob Swift"));
        assertTrue(list.getString("answer").contains("Ann Trip"));

        JSONObject filtered = AgentOrchestrator.handleUserMessage(db, user(),
                "Show couriers matching ann.");
        db.commit();
        assertTrue(filtered.getString("answer").contains("Ann Trip"));
        assertFalse(filtered.getString("answer").contains("Bob Swift"));
    }

    @Test
    void listToolNeverLeaksRecordValues() throws Exception {
        DynamicDataService.save(db, admin(), "courier", null, new JSONObject()
                .put("name", "Secret Carrier").put("badge", "TOP-SECRET-42"));
        db.commit();
        ToolResult r = ToolRegistry.invoke(new ToolContext(db, user()), "app.courier.list",
                new JSONObject());
        assertTrue(r.isOk());
        //  Only id + label leave the tool — the encrypted badge (or any other
        //  field) never enters the LLM-visible result.
        String data = r.getData().toString();
        assertFalse(data.contains("TOP-SECRET-42"));
        assertFalse(data.contains("badge"));
        assertTrue(data.contains("Secret Carrier"));   // the label field only
    }

    @Test
    void dynamicToolsHonorPermissionsAndAudit() throws Exception {
        Actor readonly = new Actor("usereader", Set.of(Permissions.READ));
        ToolResult r = ToolRegistry.invoke(new ToolContext(db, readonly), "app.courier.create",
                new JSONObject().put("name", "Nope"));
        assertFalse(r.isOk());
        assertTrue(r.getError().contains("Permission denied"));
        db.commit();
        assertTrue(db.exists("select 1 from llm_tool_call where tool_name = 'app.courier.create' "
                + "and actor = 'usereader' and status = 'denied'"));
        assertFalse(db.exists("select 1 from d_courier where name = 'Nope'"));

        //  The catalog-generated tools appear in the caller's tool catalog.
        JSONArray tools = ToolRegistry.list(db, readonly);
        boolean sawList = false, sawCreate = false;
        for (int i = 0; i < tools.length(); i++) {
            String name = tools.getJSONObject(i).getString("name");
            if ("app.courier.list".equals(name))
                sawList = true;
            if ("app.courier.create".equals(name))
                sawCreate = true;
        }
        assertTrue(sawList);            // read permission suffices
        assertFalse(sawCreate);         // write-gated tools stay hidden
    }

    @Test
    void editPhrasesOpenTheForm() throws Exception {
        //  The owner's live transcript (2026-07-23): "Edit employees" must
        //  point at the built form, not at remembered information.
        Actor actor = user();
        JSONObject r = AgentOrchestrator.handleUserMessage(db, actor, "Edit couriers");
        db.commit();
        //  The couriers form exists but has no navigation button.
        assertTrue(r.getString("answer").contains("no navigation button yet"),
                r.getString("answer"));
        JSONObject evidence = r.getJSONArray("evidence").getJSONObject(0);
        assertEquals("form", evidence.getString("type"));
        assertEquals("couriers", evidence.getString("form"));

        //  A form named directly works too.
        r = AgentOrchestrator.handleUserMessage(db, actor, "Open the couriers form.");
        db.commit();
        assertEquals("couriers", r.getJSONArray("evidence").getJSONObject(0).getString("form"));

        //  Even when a real provider (mis)classifies it as a plain question,
        //  the deterministic data-shape rescue answers correctly (observed
        //  live: gemma classified "Edit employees" as question).
        com.llmbase.llm.MockLlmClient.register("classifyIntent", "edit the couriers",
                new JSONObject().put("intent", "question"));
        try {
            r = AgentOrchestrator.handleUserMessage(db, actor, "Edit the couriers");
            db.commit();
            assertTrue(r.getString("answer").contains("form"), r.getString("answer"));
            assertFalse(r.getString("answer").contains("remembered information"));
        } finally {
            com.llmbase.llm.MockLlmClient.clearFixtures();
        }
    }

    @Test
    void openWithoutAFormGivesBuildGuidance() throws Exception {
        //  An entity with no form: the answer says how to build one.
        BuildEngine.applyInstruction(db, admin(), "formless entity", new JSONArray()
                .put(new JSONObject().put("op", "define_entity").put("name", "formless")
                        .put("fields", new JSONArray().put(new JSONObject()
                                .put("name", "name").put("type", "text")))));
        db.commit();
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user(), "Edit formlesses");
        db.commit();
        assertTrue(r.getString("answer").contains("no input form"), r.getString("answer"));
        assertTrue(r.getString("answer").contains("Build mode"));
    }

    @Test
    void unresolvableDataPhrasesDegradeGracefully() throws Exception {
        //  Data-shaped but no such entity: falls through to the question flow,
        //  never an error, never a guess.
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user(),
                "Add a spaceship named Enterprise.");
        db.commit();
        assertFalse(r.getString("answer").contains("Added"));
        assertFalse(db.exists("select 1 from information_schema.tables "
                + "where table_schema = current_schema() and table_name = 'd_spaceship'"));
    }
}
