package com.llmbase.builder;

import java.sql.Statement;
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
import com.llmbase.tenant.TenantSchema;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The build engine (LLMBase-Spec.md M3): ops applied programmatically produce
 * working tables, catalog rows, forms, and navigation — the §1 narrative built
 * end-to-end through service calls alone, plus every validator guard.  No LLM
 * anywhere.
 */
class BuildEngineTest {

    private static final String TEST_KEY = "L4gclXAWlXjjOWJdmC0RyEXA5V6BIrIVdBTn+PxwUSI=";

    private static Connection db;

    static Actor admin() {
        return new Actor("builder", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        Config.setInstance(new Config(key ->
                "LlmBaseEncryptionKey".equals(key) ? TEST_KEY : null));
        //  A dedicated tenant so t1/t2 stay pristine for the tenant-shape tests.
        TenantInfo ti = TenantProvisioner.createTenant(db, "b1", "Builder Test Tenant", true);
        db.commit();
        TenantSchema.use(db, ti.getTenantId());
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

    // ---------------------------------------------------------------- helpers

    static JSONObject op(String kind) {
        JSONObject o = new JSONObject();
        o.put("op", kind);
        return o;
    }

    static JSONObject field(String name, String type) {
        JSONObject f = new JSONObject();
        f.put("name", name);
        f.put("type", type);
        return f;
    }

    static JSONObject apply(Connection db, String text, JSONObject... ops) throws Exception {
        JSONArray arr = new JSONArray();
        for (JSONObject o : ops)
            arr.put(o);
        JSONObject result = BuildEngine.applyInstruction(db, admin(), text, arr);
        db.commit();
        return result;
    }

    static BuildException rejected(Connection db, JSONObject... ops) throws Exception {
        JSONArray arr = new JSONArray();
        for (JSONObject o : ops)
            arr.put(o);
        BuildException e = assertThrows(BuildException.class,
                () -> BuildEngine.applyInstruction(db, admin(), "test", arr));
        db.rollback();
        return e;
    }

    static boolean tableExists(String table) throws Exception {
        return db.fetchOne("select 1 x from information_schema.tables "
                + "where table_schema = current_schema() and table_name = ?", table) != null;
    }

    static String columnType(String table, String column) throws Exception {
        Record r = db.fetchOne("select data_type from information_schema.columns "
                + "where table_schema = current_schema() and table_name = ? and column_name = ?",
                table, column);
        return r == null ? null : r.getString("data_type");
    }

    // -------------------------------------------------- the canonical narrative

    @Test
    void narrativeBuildsTheEmployeeProjectApp() throws Exception {
        //  Other tests share this tenant and JUnit orders methods its own way —
        //  measure the build log relative to where it starts.
        int seqBefore = db.fetchOne("select coalesce(max(seq), 0) n from app_build_log").getInt("n");

        //  1. "I have employees.  I keep their name, home address, personal phone
        //     number, personal email address, and start date."
        apply(db, "I have employees with name, home address, personal phone, personal email, start date.",
                op("define_entity").put("name", "employee").put("fields", new JSONArray()
                        .put(field("name", "text").put("required", true))
                        .put(field("home_address", "text"))
                        .put(field("personal_phone", "text"))
                        .put(field("personal_email", "text"))
                        .put(field("start_date", "date"))));
        assertTrue(tableExists("d_employee"));
        assertEquals("text", columnType("d_employee", "name"));
        assertEquals("integer", columnType("d_employee", "start_date"));   // Kiss YYYYMMDD
        Catalog cat = Catalog.get(db);
        assertEquals("name", cat.entities.get("employee").labelField);    // first required text

        //  2. "I also store the employee's social security number.  It must be
        //     encrypted."
        apply(db, "Also store the SSN, encrypted.",
                op("add_field").put("entity", "employee").put("field",
                        field("ssn", "text").put("encrypted", true)
                                .put("label", "Social Security Number")));
        assertEquals("text", columnType("d_employee", "ssn"));

        //  3. "I need a CRUD input form for these employees" + "add a button".
        apply(db, "I need an input form for employees, with a button.",
                op("define_form").put("name", "employees").put("entity", "employee"),
                op("add_nav_item").put("form", "employees"));
        cat = Catalog.get(db);
        assertEquals(java.util.List.of("name", "home_address", "personal_phone",
                        "personal_email", "start_date", "ssn"),
                cat.forms.get("employees").fieldOrder);
        assertEquals(1, cat.nav.size());
        assertEquals("Employees", cat.nav.get(0).label);

        //  4. "I like the fields in a different order."
        apply(db, "Reorder the employee form.",
                op("reorder_form_fields").put("form", "employees").put("order", new JSONArray()
                        .put("name").put("start_date").put("personal_email")
                        .put("personal_phone").put("home_address").put("ssn")));
        cat = Catalog.get(db);
        assertEquals(java.util.List.of("name", "start_date", "personal_email",
                        "personal_phone", "home_address", "ssn"),
                cat.forms.get("employees").fieldOrder);

        //  5. "I want to track projects."
        apply(db, "I track projects with a name and description.",
                op("define_entity").put("name", "project").put("fields", new JSONArray()
                        .put(field("name", "text").put("required", true))
                        .put(field("description", "longtext"))),
                op("define_form").put("name", "projects").put("entity", "project"),
                op("add_nav_item").put("form", "projects"));

        //  6. "I assign employees to projects."
        apply(db, "I assign employees to projects.",
                op("define_relationship").put("name", "employee_project")
                        .put("from", "employee").put("to", "project"));
        assertTrue(tableExists("d_employee_project"));

        //  Use it: create an employee (SSN encrypted), a project, and assign.
        Actor actor = admin();
        long empId = DynamicDataService.save(db, actor, "employee", null, new JSONObject()
                .put("name", "John Smith")
                .put("personal_email", "john@example.com")
                .put("start_date", 20260701)
                .put("ssn", "123-45-6789"));
        db.commit();

        //  The raw column holds ciphertext, never the plain SSN.
        Record raw = db.fetchOne("select ssn from d_employee where id = ?", empId);
        assertNotNull(raw.getString("ssn"));
        assertFalse(raw.getString("ssn").contains("123-45-6789"));
        //  The service round-trips it decrypted.
        JSONObject emp = DynamicDataService.get(db, actor, "employee", empId);
        assertEquals("123-45-6789", emp.getString("ssn"));
        assertEquals(20260701, (int) emp.getInt("start_date"));

        long projId = DynamicDataService.save(db, actor, "project", null, new JSONObject()
                .put("name", "Apollo").put("description", "Moonshot"));
        db.commit();
        DynamicDataService.junctionSet(db, actor, "employee_project", empId,
                java.util.List.of(projId));
        db.commit();
        JSONArray assigned = DynamicDataService.junctionList(db, actor, "employee_project", empId);
        assertEquals(1, assigned.length());
        assertEquals("Apollo", assigned.getJSONObject(0).getString("label"));

        //  The build log carries both forms of every instruction, densely numbered.
        JSONArray log = db.fetchAllJSON("select * from app_build_log where seq > ? order by seq",
                seqBefore);
        assertEquals(6, log.length());
        for (int i = 0; i < log.length(); i++)
            assertEquals(seqBefore + i + 1, log.getJSONObject(i).getInt("seq"));
        assertTrue(log.getJSONObject(1).getString("instruction_text").contains("SSN"));
        assertTrue(log.getJSONObject(1).getString("ops_json").contains("Social Security Number"));
    }

    // -------------------------------------------------------------- validation

    @Test
    void wholeBatchIsValidatedAndAllProblemsReported() throws Exception {
        BuildException e = rejected(db,
                op("define_entity").put("name", "badtype").put("fields", new JSONArray()
                        .put(field("x", "starship"))),
                op("add_field").put("entity", "no_such_entity").put("field", field("y", "text")));
        assertTrue(e.getMessage().contains("unknown type 'starship'"), e.getMessage());
        assertTrue(e.getMessage().contains("no active entity 'no_such_entity'"), e.getMessage());
        assertFalse(tableExists("d_badtype"));
        assertFalse(db.exists("select 1 from app_entity where name = 'badtype'"));
    }

    @Test
    void identifiersAreSanitizedAndGuarded() throws Exception {
        //  A messy label sanitizes to snake_case.
        apply(db, "sanitize test",
                op("define_entity").put("name", "  Vendor  Contact! ").put("fields", new JSONArray()
                        .put(field("Full Name", "text"))));
        Catalog cat = Catalog.get(db);
        assertNotNull(cat.entities.get("vendor_contact"));
        assertEquals("full_name", cat.entities.get("vendor_contact").fields.get(0).name);
        assertEquals("Full Name", cat.entities.get("vendor_contact").fields.get(0).label);

        //  Reserved words, reserved prefixes, and fixed columns are rejected.
        assertTrue(rejected(db, op("define_entity").put("name", "select"))
                .getMessage().contains("reserved word"));
        assertTrue(rejected(db, op("define_entity").put("name", "llm_hax"))
                .getMessage().contains("reserved prefix"));
        assertTrue(rejected(db, op("add_field").put("entity", "vendor_contact")
                .put("field", field("id", "text")))
                .getMessage().contains("fixed column"));
    }

    @Test
    void duplicatesAreRejected() throws Exception {
        apply(db, "dup base",
                op("define_entity").put("name", "dup_one").put("fields", new JSONArray()
                        .put(field("title", "text"))));
        assertTrue(rejected(db, op("define_entity").put("name", "dup_one"))
                .getMessage().contains("already exists"));
        assertTrue(rejected(db, op("add_field").put("entity", "dup_one")
                .put("field", field("title", "text")))
                .getMessage().contains("already has a field"));
    }

    @Test
    void lookupsValidateChoices() throws Exception {
        apply(db, "status lookup",
                op("define_lookup").put("name", "dl_status").put("values", new JSONArray()
                        .put(new JSONObject().put("value", "active").put("label", "Active"))
                        .put(new JSONObject().put("value", "inactive"))),
                op("define_entity").put("name", "dl_thing").put("fields", new JSONArray()
                        .put(field("title", "text"))
                        .put(field("status", "lookup").put("lookup", "dl_status"))));
        Actor actor = admin();
        long id = DynamicDataService.save(db, actor, "dl_thing", null, new JSONObject()
                .put("title", "x").put("status", "active"));
        db.commit();
        assertTrue(id > 0);
        Exception bad = assertThrows(Exception.class, () ->
                DynamicDataService.save(db, actor, "dl_thing", null, new JSONObject()
                        .put("title", "y").put("status", "bogus")));
        assertTrue(bad.getMessage().contains("not a valid choice"));
        db.rollback();
        //  An unknown lookup is caught at build time.
        assertTrue(rejected(db, op("define_entity").put("name", "dl_bad").put("fields",
                new JSONArray().put(field("s", "lookup").put("lookup", "no_such_lookup"))))
                .getMessage().contains("no lookup"));
    }

    @Test
    void renamesPreserveData() throws Exception {
        apply(db, "rename base",
                op("define_entity").put("name", "rn_customer").put("fields", new JSONArray()
                        .put(field("full_name", "text").put("required", true))));
        Actor actor = admin();
        long id = DynamicDataService.save(db, actor, "rn_customer", null,
                new JSONObject().put("full_name", "Acme"));
        db.commit();

        apply(db, "rename entity and field",
                op("rename_entity").put("from", "rn_customer").put("to", "rn_client"),
                op("rename_field").put("entity", "rn_client")
                        .put("from", "full_name").put("to", "company_name"));
        assertTrue(tableExists("d_rn_client"));
        assertFalse(tableExists("d_rn_customer"));
        JSONObject row = DynamicDataService.get(db, actor, "rn_client", id);
        assertEquals("Acme", row.getString("company_name"));
        //  The label field followed the rename.
        assertEquals("company_name", Catalog.get(db).entities.get("rn_client").labelField);
    }

    @Test
    void softRemoveHidesAndPhysicalDropDestroys() throws Exception {
        apply(db, "remove base",
                op("define_entity").put("name", "rm_thing").put("fields", new JSONArray()
                        .put(field("title", "text"))
                        .put(field("notes", "longtext"))),
                op("define_form").put("name", "rm_things").put("entity", "rm_thing"));
        Actor actor = admin();
        long id = DynamicDataService.save(db, actor, "rm_thing", null, new JSONObject()
                .put("title", "keep").put("notes", "secret"));
        db.commit();

        //  Soft remove: hidden from the service and forms, column intact.
        apply(db, "hide notes", op("remove_field").put("entity", "rm_thing").put("field", "notes"));
        JSONObject row = DynamicDataService.get(db, actor, "rm_thing", id);
        assertFalse(row.has("notes"));
        assertEquals("text", columnType("d_rm_thing", "notes"));
        assertTrue(db.fetchOne("select notes from d_rm_thing where id = ?", id)
                .getString("notes").equals("secret"));
        Exception e = assertThrows(Exception.class, () ->
                DynamicDataService.save(db, actor, "rm_thing", id, new JSONObject().put("notes", "x")));
        assertTrue(e.getMessage().contains("not a field"));
        db.rollback();

        //  Physical drop: the column is gone.
        apply(db, "drop notes data", op("drop_field_data").put("entity", "rm_thing").put("field", "notes"));
        assertNull(columnType("d_rm_thing", "notes"));

        //  Soft-remove the entity: hidden (with its form), table intact.
        apply(db, "hide entity", op("remove_entity").put("name", "rm_thing"));
        assertTrue(tableExists("d_rm_thing"));
        assertThrows(Exception.class, () -> DynamicDataService.get(db, actor, "rm_thing", id));
        assertFalse(Catalog.get(db).forms.get("rm_things").active);

        //  Physical drop: table and catalog rows gone.
        apply(db, "drop entity data", op("drop_entity_data").put("name", "rm_thing"));
        assertFalse(tableExists("d_rm_thing"));
        assertFalse(db.exists("select 1 from app_entity where name = 'rm_thing'"));
        assertFalse(db.exists("select 1 from app_form where name = 'rm_things'"));
    }

    @Test
    void referencedEntitiesCannotBeRemoved() throws Exception {
        apply(db, "ref base",
                op("define_entity").put("name", "ref_dept").put("fields", new JSONArray()
                        .put(field("name", "text").put("required", true))),
                op("define_entity").put("name", "ref_emp").put("fields", new JSONArray()
                        .put(field("name", "text"))
                        .put(field("department", "reference").put("entity", "ref_dept"))),
                op("define_relationship").put("name", "ref_emp_dept")
                        .put("from", "ref_emp").put("to", "ref_dept"));

        assertTrue(rejected(db, op("remove_entity").put("name", "ref_dept"))
                .getMessage().contains("references it"));
        assertTrue(rejected(db, op("drop_entity_data").put("name", "ref_dept"))
                .getMessage().contains("physically"));

        //  Referential integrity holds on the data too.
        Actor actor = admin();
        long dept = DynamicDataService.save(db, actor, "ref_dept", null,
                new JSONObject().put("name", "Engineering"));
        long emp = DynamicDataService.save(db, actor, "ref_emp", null,
                new JSONObject().put("name", "Jo").put("department", dept));
        db.commit();
        assertTrue(emp > 0);
        Exception bad = assertThrows(Exception.class, () ->
                DynamicDataService.save(db, actor, "ref_emp", null,
                        new JSONObject().put("name", "Zed").put("department", 999999)));
        assertTrue(bad.getMessage().contains("no ref_dept"));
        db.rollback();
        Exception blocked = assertThrows(Exception.class, () ->
                DynamicDataService.delete(db, actor, "ref_dept", dept));
        assertTrue(blocked.getMessage().contains("still reference it"));
        db.rollback();
    }

    @Test
    void encryptionLifecycle() throws Exception {
        apply(db, "enc base",
                op("define_entity").put("name", "enc_person").put("fields", new JSONArray()
                        .put(field("name", "text").put("required", true))
                        .put(field("bank_account", "text"))));
        Actor actor = admin();
        long id = DynamicDataService.save(db, actor, "enc_person", null, new JSONObject()
                .put("name", "Pat").put("bank_account", "999-888"));
        db.commit();
        //  Plain today.
        assertEquals("999-888", db.fetchOne("select bank_account from d_enc_person where id = ?", id)
                .getString("bank_account"));

        //  Encrypt in place: existing rows are re-written in the same instruction.
        apply(db, "encrypt bank accounts",
                op("alter_field").put("entity", "enc_person").put("field", "bank_account")
                        .put("set", new JSONObject().put("encrypted", true)));
        String stored = db.fetchOne("select bank_account from d_enc_person where id = ?", id)
                .getString("bank_account");
        assertNotEquals("999-888", stored);
        assertEquals("999-888", DynamicDataService.get(db, actor, "enc_person", id)
                .getString("bank_account"));

        //  Decrypt-in-place is rejected (D-M8).
        assertTrue(rejected(db, op("alter_field").put("entity", "enc_person")
                .put("field", "bank_account")
                .put("set", new JSONObject().put("encrypted", false)))
                .getMessage().contains("not supported"));

        //  Without the installation key, defining an encrypted field fails loudly.
        Config.setInstance(new Config(key -> null));
        try {
            assertTrue(rejected(db, op("add_field").put("entity", "enc_person")
                    .put("field", field("pin", "text").put("encrypted", true)))
                    .getMessage().contains("LlmBaseEncryptionKey"));
        } finally {
            Config.setInstance(new Config(key ->
                    "LlmBaseEncryptionKey".equals(key) ? TEST_KEY : null));
        }
    }

    @Test
    void reorderMustBeAPermutation() throws Exception {
        apply(db, "perm base",
                op("define_entity").put("name", "perm_x").put("fields", new JSONArray()
                        .put(field("a", "text")).put(field("b", "text"))),
                op("define_form").put("name", "perm_form").put("entity", "perm_x"));
        assertTrue(rejected(db, op("reorder_form_fields").put("form", "perm_form")
                .put("order", new JSONArray().put("a")))
                .getMessage().contains("exactly the form's active fields"));
        assertTrue(rejected(db, op("reorder_form_fields").put("form", "perm_form")
                .put("order", new JSONArray().put("a").put("a")))
                .getMessage().contains("twice"));
    }

    @Test
    void navGuards() throws Exception {
        apply(db, "nav base",
                op("define_entity").put("name", "nav_x").put("fields", new JSONArray()
                        .put(field("t", "text"))),
                op("define_form").put("name", "nav_form").put("entity", "nav_x"),
                op("add_nav_item").put("form", "nav_form"));
        assertTrue(rejected(db, op("add_nav_item").put("form", "nav_form"))
                .getMessage().contains("already on the navigation"));
        apply(db, "nav off", op("remove_nav_item").put("form", "nav_form"));
        assertTrue(rejected(db, op("remove_nav_item").put("form", "nav_form"))
                .getMessage().contains("not on the navigation"));
    }

    @Test
    void midApplyFailureRollsTheWholeInstructionBack() throws Exception {
        //  A physical table the catalog does not know about: validation passes,
        //  the second op's CREATE TABLE fails, and the FIRST op's work must
        //  roll back with it.
        try (Statement st = db.getSQLConnection().createStatement()) {
            st.execute("create table d_ghost (x integer)");
        }
        db.commit();
        try {
            JSONArray ops = new JSONArray()
                    .put(op("define_entity").put("name", "atomic_ok")
                            .put("fields", new JSONArray().put(field("t", "text"))))
                    .put(op("define_entity").put("name", "ghost")
                            .put("fields", new JSONArray().put(field("t", "text"))));
            assertThrows(Exception.class,
                    () -> BuildEngine.applyInstruction(db, admin(), "atomicity", ops));
            db.rollback();
            assertFalse(tableExists("d_atomic_ok"));
            assertFalse(db.exists("select 1 from app_entity where name = 'atomic_ok'"));
            assertFalse(db.exists("select 1 from app_build_log where instruction_text = 'atomicity'"));
        } finally {
            try (Statement st = db.getSQLConnection().createStatement()) {
                st.execute("drop table d_ghost");
            }
            db.commit();
        }
    }

    @Test
    void buildRequiresAdminPermission() throws Exception {
        Actor writer = new Actor("mere_writer", Set.of(Permissions.READ, Permissions.WRITE));
        JSONArray ops = new JSONArray().put(op("define_entity").put("name", "not_allowed"));
        assertThrows(com.llmbase.security.PermissionException.class,
                () -> BuildEngine.applyInstruction(db, writer, "nope", ops));
        db.rollback();
        assertFalse(db.exists("select 1 from app_entity where name = 'not_allowed'"));
    }
}
