package com.llmbase.builder;

import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.Config;
import com.llmbase.TestDb;
import com.llmbase.catalog.Catalog;
import com.llmbase.data.DynamicDataService;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;
import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantProvisioner;
import com.llmbase.tenant.TenantRegistry;

import static org.junit.jupiter.api.Assertions.*;

/**
 * THE ACCEPTANCE TEST (LLMBase-Spec.md M6): the owner's canonical narrative
 * (§1), sentence by sentence, through the full builder pipeline — English →
 * compile → validate → plan → apply — and then the built application is USED.
 * Every future change must keep this story working.
 */
class NarrativeTest {

    private static final String TEST_KEY = "n61yCcpxeYUZ0FL07S9VBpUUFEXm1z9lHNo/eBRWQZ8=";

    private static Connection db;

    private static Actor admin() {
        return new Actor("owner", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        Config.setInstance(new Config(key ->
                "LlmBaseEncryptionKey".equals(key) ? TEST_KEY : null));
        TenantInfo ti = TenantProvisioner.createTenant(db, "m2", "Narrative Tenant", true);
        db.commit();
        TenantRegistry.load(db);
        TestDb.seedMockLlmSettings(db, ti.getTenantId());
        TestDb.useTenant(db, ti.getTenantId());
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

    /** One narrative turn: propose the instruction, then apply the plan. */
    private static void say(String instruction) throws Exception {
        JSONObject plan = BuilderService.propose(db, admin(), instruction);
        BuildEngine.applyInstruction(db, admin(), instruction, plan.getJSONArray("ops"));
        db.commit();
    }

    @Test
    void theCanonicalNarrative() throws Exception {
        //  "I have employees. With these employees, I keep their name, home
        //   address, personal phone number, personal email address, and start
        //   date.  The system builds whatever SQL tables it needs."
        say("I have employees. With these employees, I keep their name, home address, "
                + "personal phone number, personal email address, and start date.");

        //  "I later tell it, I also store the employee's social security account
        //   number.  That number must be encrypted."
        say("I also store the employee's social security account number. "
                + "That number must be encrypted.");

        //  "I then say, I need an input form for these employees... add a button
        //   to get to the form."
        say("I need an input form for these employees. Add a button to get to the form.");

        //  "I tell you I like the fields in a different order."
        say("I like the fields in a different order: name, start date, personal email address, "
                + "personal phone number, home address, social security account number.");

        //  "Later I say I want to track projects..."
        say("I want to track projects. For each project I keep a name and a description.");
        say("I need an input form for these projects. Add a button to get to the form.");

        //  "Next I tell you that I assign employees to projects."
        say("I assign employees to projects.");

        //  ------------------------------------------------------------ verify
        Catalog cat = Catalog.get(db);
        assertEquals(java.util.List.of("name", "start_date", "personal_email_address",
                        "personal_phone_number", "home_address", "social_security_account_number"),
                cat.forms.get("employees").fieldOrder);
        assertEquals(2, cat.nav.size());
        assertNotNull(cat.relationships.get("employee_project"));

        //  ...and USE the application it built.
        Actor actor = admin();
        long empId = DynamicDataService.save(db, actor, "employee", null, new JSONObject()
                .put("name", "Blake M")
                .put("home_address", "1 Main St")
                .put("start_date", 20260901)
                .put("social_security_account_number", "222-33-4444"));
        long projId = DynamicDataService.save(db, actor, "project", null, new JSONObject()
                .put("name", "Genesis").put("description", "The first built app"));
        db.commit();
        DynamicDataService.junctionSet(db, actor, "employee_project", empId,
                java.util.List.of(projId));
        db.commit();

        //  Encrypted at rest, decrypted in use.
        Record raw = db.fetchOne("select social_security_account_number from d_employee where id = ?",
                empId);
        assertFalse(raw.getString("social_security_account_number").contains("222-33-4444"));
        assertEquals("222-33-4444", DynamicDataService.get(db, actor, "employee", empId)
                .getString("social_security_account_number"));
        assertEquals("Genesis", DynamicDataService.junctionList(db, actor, "employee_project", empId)
                .getJSONObject(0).getString("label"));

        //  The whole story is in the build log, both forms, densely numbered.
        JSONArray log = db.fetchAllJSON("select * from app_build_log order by seq");
        assertEquals(7, log.length());
        assertTrue(log.getJSONObject(1).getString("instruction_text").contains("must be encrypted"));
        assertTrue(log.getJSONObject(1).getString("ops_json").contains("\"encrypted\":true"));
    }
}
