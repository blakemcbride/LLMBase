package com.llmbase.builder;

import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.TestDb;
import com.llmbase.agent.AgentOrchestrator;
import com.llmbase.catalog.Catalog;
import com.llmbase.llm.MockLlmClient;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;
import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantProvisioner;
import com.llmbase.tenant.TenantRegistry;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The builder conversation's engine side (LLMBase-Spec.md M5): English
 * instructions compile to ops through the (mock) LLM, validation problems feed
 * one compile retry, destructive ops are surfaced for the stronger
 * confirmation, and the Use-mode guard routes build-shaped messages to Build
 * mode.  All deterministic — no LLM server anywhere.
 */
class BuilderTest {

    private static Connection db;

    private static Actor admin() {
        return new Actor("bldr", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        //  A dedicated tenant WITH mock LLM settings (propose talks to the LLM).
        TenantInfo ti = TenantProvisioner.createTenant(db, "m1", "Builder LLM Tenant", true);
        db.commit();
        TenantRegistry.load(db);
        TestDb.seedMockLlmSettings(db, ti.getTenantId());
        TestDb.useTenant(db, ti.getTenantId());
        Catalog.reset();
    }

    @AfterAll
    static void teardown() throws Exception {
        if (db != null) {
            db.commit();
            db.close();
        }
    }

    @AfterEach
    void cleanFixtures() {
        MockLlmClient.clearFixtures();
    }

    // ------------------------------------------------- the grammar (compile)

    @Test
    void narrativeSentencesCompileToTheExpectedOps() {
        //  1. define_entity with typed fields.
        JSONObject r = MockBuildCompiler.compile(
                "I have employees. With these employees, I keep their name, home address, "
                + "personal phone number, personal email address, and start date.", null);
        JSONArray ops = r.getJSONArray("ops");
        assertEquals(1, ops.length());
        JSONObject op = ops.getJSONObject(0);
        assertEquals("define_entity", op.getString("op"));
        assertEquals("employee", op.getString("name"));
        JSONArray fields = op.getJSONArray("fields");
        assertEquals(5, fields.length());
        assertEquals("name", fields.getJSONObject(0).getString("name"));
        assertTrue(fields.getJSONObject(0).getBoolean("required"));
        assertEquals("start_date", fields.getJSONObject(4).getString("name"));
        assertEquals("date", fields.getJSONObject(4).getString("type"));

        //  2. add_field, encrypted.
        r = MockBuildCompiler.compile(
                "I also store the employee's social security account number. "
                + "That number must be encrypted.", null);
        op = r.getJSONArray("ops").getJSONObject(0);
        assertEquals("add_field", op.getString("op"));
        assertEquals("employee", op.getString("entity"));
        assertEquals("social_security_account_number",
                op.getJSONObject("field").getString("name"));
        assertTrue(op.getJSONObject("field").getBoolean("encrypted"));

        //  3. define_form + nav button.
        r = MockBuildCompiler.compile(
                "I need an input form for these employees. Add a button to get to the form.", null);
        ops = r.getJSONArray("ops");
        assertEquals(2, ops.length());
        assertEquals("define_form", ops.getJSONObject(0).getString("op"));
        assertEquals("employees", ops.getJSONObject(0).getString("name"));
        assertEquals("employee", ops.getJSONObject(0).getString("entity"));
        assertEquals("add_nav_item", ops.getJSONObject(1).getString("op"));

        //  4. reorder against the catalog's matching form.
        JSONObject catalog = new JSONObject().put("forms", new JSONArray().put(
                new JSONObject().put("name", "employees").put("entity", "employee")
                        .put("fields", new JSONArray()
                                .put(new JSONObject().put("name", "name"))
                                .put(new JSONObject().put("name", "start_date")))));
        r = MockBuildCompiler.compile(
                "I like the fields in a different order: start date, name.", catalog);
        op = r.getJSONArray("ops").getJSONObject(0);
        assertEquals("reorder_form_fields", op.getString("op"));
        assertEquals("employees", op.getString("form"));
        assertEquals("start_date", op.getJSONArray("order").getString(0));

        //  5. track projects.
        r = MockBuildCompiler.compile(
                "I want to track projects. For each project I keep a name and a description.", null);
        op = r.getJSONArray("ops").getJSONObject(0);
        assertEquals("define_entity", op.getString("op"));
        assertEquals("project", op.getString("name"));

        //  6. assignment relationship.
        r = MockBuildCompiler.compile("I assign employees to projects.", null);
        op = r.getJSONArray("ops").getJSONObject(0);
        assertEquals("define_relationship", op.getString("op"));
        assertEquals("employee", op.getString("from"));
        assertEquals("project", op.getString("to"));

        //  Not a build instruction: empty ops.
        assertEquals(0, MockBuildCompiler.compile("What is my name?", null)
                .getJSONArray("ops").length());
    }

    // ----------------------------------------------------------- propose()

    @Test
    void proposeCompilesValidatesAndPlansEndToEnd() throws Exception {
        JSONObject plan = BuilderService.propose(db, admin(),
                "I have vendors. With these vendors, I keep their name and start date.");
        db.rollback();   // propose applies nothing
        assertTrue(plan.getString("summary").contains("define_entity"));
        JSONArray ops = plan.getJSONArray("ops");
        assertEquals("vendor", ops.getJSONObject(0).getString("name"));
        assertEquals(0, plan.getJSONArray("destructive").length());
        //  The deterministic plan lines are derived from the ops themselves.
        assertTrue(plan.getJSONArray("plan").getString(0)
                .contains("Create record type 'vendor'"));
        assertTrue(plan.getJSONArray("plan").getString(0).contains("name (text, required)"));
        //  Nothing was applied or logged.
        assertFalse(db.exists("select 1 from app_entity where name = 'vendor'"));
    }

    @Test
    void unintelligibleInstructionsAreRejectedWithGuidance() throws Exception {
        BuildException e = assertThrows(BuildException.class,
                () -> BuilderService.propose(db, admin(), "Fnord the wibble sideways."));
        db.rollback();
        assertTrue(e.getMessage().contains("could not turn that into build operations"));
    }

    @Test
    void validationProblemsFeedOneCompileRetry() throws Exception {
        //  First compile answers with an invalid op (bad type); the retry —
        //  whose instruction carries the validator's findings — answers well.
        JSONObject bad = new JSONObject().put("summary", "bad").put("ops", new JSONArray()
                .put(new JSONObject().put("op", "define_entity").put("name", "retry_probe")
                        .put("fields", new JSONArray().put(new JSONObject()
                                .put("name", "x").put("type", "starship")))));
        JSONObject good = new JSONObject().put("summary", "good").put("ops", new JSONArray()
                .put(new JSONObject().put("op", "define_entity").put("name", "retry_probe")
                        .put("fields", new JSONArray().put(new JSONObject()
                                .put("name", "x").put("type", "text")))));
        MockLlmClient.registerOnce("compileBuildOps", "retry-probe-instruction", bad);
        MockLlmClient.register("compileBuildOps", "retry-probe-instruction", good);

        JSONObject plan = BuilderService.propose(db, admin(), "retry-probe-instruction");
        db.rollback();
        assertEquals("good", plan.getString("summary"));
        assertEquals("text", plan.getJSONArray("ops").getJSONObject(0)
                .getJSONArray("fields").getJSONObject(0).getString("type"));
    }

    @Test
    void destructiveOpsAreSurfacedForTypedConfirmation() throws Exception {
        //  Something real to destroy.
        BuildEngine.applyInstruction(db, admin(), "zombie entity", new JSONArray()
                .put(new JSONObject().put("op", "define_entity").put("name", "zombie")
                        .put("fields", new JSONArray().put(new JSONObject()
                                .put("name", "t").put("type", "text")))));
        db.commit();
        JSONObject fixture = new JSONObject().put("summary", "destroy zombie")
                .put("ops", new JSONArray().put(new JSONObject()
                        .put("op", "drop_entity_data").put("name", "zombie")));
        MockLlmClient.register("compileBuildOps", "obliterate", fixture);

        JSONObject plan = BuilderService.propose(db, admin(), "obliterate the zombies");
        db.rollback();
        assertEquals(1, plan.getJSONArray("destructive").length());
        assertEquals("zombie", plan.getJSONArray("destructive").getString(0));
        //  Proposing destroyed nothing.
        assertTrue(db.exists("select 1 from app_entity where name = 'zombie'"));
    }

    @Test
    void useModeGuardsBuildShapedMessages() throws Exception {
        Actor user = new Actor("bldr_user", Set.of(Permissions.READ, Permissions.WRITE));
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user,
                "I have llamas. With these llamas, I keep their name.");
        db.commit();
        assertTrue(r.getString("answer").contains("Build mode"));
        //  And nothing was built.
        assertFalse(db.exists("select 1 from app_entity where name = 'llama'"));

        //  Ordinary messages are untouched by the guard.
        assertFalse(BuilderService.isBuildShaped("What is my name?"));
        assertTrue(BuilderService.isBuildShaped("I need an input form for these employees."));
    }
}
