package com.llmbase.builder;

import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;
import org.kissweb.database.Connection;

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
 * The master selector — "I first select the client with a dropdown, then a grid
 * shows that client's projects."  A form scoped by one of its entity's reference
 * fields puts that field ON the screen as the first thing selected, lists only the
 * selected parent's records, and files new records under it; the field then belongs
 * to neither the list nor the add/edit popup.
 * <br><br>
 * Before this existed a many-to-one reference had exactly one rendering — a dropdown
 * inside the popup — so no phrasing of the instruction could produce the screen the
 * user was describing.
 */
class ScopedFormTest {

    private static Connection db;
    private static TenantInfo source;

    static Actor admin() {
        return new Actor("builder", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        Config.setInstance(new Config(key -> null));
        source = TenantProvisioner.createTenant(db, "sf1", "Scoped Form Tenant", true);
        db.commit();
        TenantSchema.use(db, source.getTenantId());
        Catalog.reset();

        //  A client/project application: projects reference their client.
        apply("I want to track clients.",
                op("define_entity").put("name", "client").put("fields", new JSONArray()
                        .put(field("client_name", "text").put("required", true))
                        .put(field("state", "text"))
                        .put(field("email_address", "text"))));
        apply("Each client can have any number of projects.",
                op("define_entity").put("name", "project").put("fields", new JSONArray()
                        .put(field("project_name", "text").put("required", true))
                        .put(field("client", "reference").put("entity", "client"))));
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
        return new JSONObject().put("op", kind);
    }

    static JSONObject field(String name, String type) {
        return new JSONObject().put("name", name).put("type", type);
    }

    static JSONObject apply(String text, JSONObject... ops) throws Exception {
        JSONArray arr = new JSONArray();
        for (JSONObject o : ops)
            arr.put(o);
        JSONObject result = BuildEngine.applyInstruction(db, admin(), text, arr);
        db.commit();
        return result;
    }

    static BuildException rejected(JSONObject... ops) throws Exception {
        JSONArray arr = new JSONArray();
        for (JSONObject o : ops)
            arr.put(o);
        BuildException e = assertThrows(BuildException.class,
                () -> BuildEngine.applyInstruction(db, admin(), "test", arr));
        db.rollback();
        return e;
    }

    // -------------------------------------------------------------- the screen

    @Test
    void theSelectorScopesTheListAndFilesNewRecordsUnderTheParent() throws Exception {
        apply("A CRUD screen for projects; I first select the client with a dropdown.",
                op("define_form").put("name", "projects").put("entity", "project")
                        .put("scope_field", "client"),
                op("add_nav_item").put("form", "projects"));

        Catalog cat = Catalog.get(db);
        assertEquals("client", cat.forms.get("projects").scopeField);

        //  The screen gets everything it needs to render the selector: which field,
        //  its label, and the record type it picks from.
        JSONObject form = null;
        JSONArray forms = CatalogJson.toJson(cat).getJSONArray("forms");
        for (int i = 0; i < forms.length(); i++)
            if ("projects".equals(forms.getJSONObject(i).getString("name")))
                form = forms.getJSONObject(i);
        assertNotNull(form);
        assertEquals("client", form.getString("scopeField"));
        assertEquals("client", form.getJSONObject("scope").getString("refEntity"));
        assertEquals("reference", form.getJSONObject("scope").getString("type"));

        //  Two clients, each with its own projects.
        Actor actor = admin();
        long acme = DynamicDataService.save(db, actor, "client", null,
                new JSONObject().put("client_name", "Acme"));
        long globex = DynamicDataService.save(db, actor, "client", null,
                new JSONObject().put("client_name", "Globex"));
        DynamicDataService.save(db, actor, "project", null,
                new JSONObject().put("project_name", "Acme Rollout").put("client", acme));
        DynamicDataService.save(db, actor, "project", null,
                new JSONObject().put("project_name", "Acme Support").put("client", acme));
        DynamicDataService.save(db, actor, "project", null,
                new JSONObject().put("project_name", "Globex Portal").put("client", globex));
        db.commit();

        //  The grid of a scoped screen shows ONLY the selected client's projects.
        JSONArray acmeRows = DynamicDataService.list(db, actor, "project", null, "client", acme);
        assertEquals(2, acmeRows.length());
        for (int i = 0; i < acmeRows.length(); i++)
            assertTrue(acmeRows.getJSONObject(i).getString("project_name").startsWith("Acme"));

        JSONArray globexRows = DynamicDataService.list(db, actor, "project", null, "client", globex);
        assertEquals(1, globexRows.length());
        assertEquals("Globex Portal", globexRows.getJSONObject(0).getString("project_name"));

        //  Scope and search combine (the search box still works within the parent).
        assertEquals(1, DynamicDataService.list(db, actor, "project", "support", "client", acme).length());
        assertEquals(0, DynamicDataService.list(db, actor, "project", "portal", "client", acme).length());

        //  Unscoped listing is unchanged — it still sees everything.
        assertEquals(3, DynamicDataService.list(db, actor, "project", null).length());
    }

    @Test
    void setFormScopeFixesAFormThatAlreadyExists() throws Exception {
        //  The form as it comes out of a plain "make me a CRUD screen": the client
        //  is an ordinary field, so it renders inside the add/edit popup.
        apply("A CRUD screen for project reviews.",
                op("define_form").put("name", "project_reviews").put("entity", "project"));
        assertNull(Catalog.get(db).forms.get("project_reviews").scopeField);

        //  "The client selection must be the first thing selected, on the main
        //  screen — not on the popup."
        apply("Put the client selection at the top of the project reviews screen.",
                op("set_form_scope").put("form", "project_reviews").put("field", "client"));
        assertEquals("client", Catalog.get(db).forms.get("project_reviews").scopeField);

        //  And it can be taken back off.
        apply("Never mind, list every project again.",
                op("set_form_scope").put("form", "project_reviews").put("field", ""));
        assertNull(Catalog.get(db).forms.get("project_reviews").scopeField);
    }

    @Test
    void theSelectorMustBeALinkToAnotherRecordType() throws Exception {
        apply("A CRUD screen for project plans.",
                op("define_form").put("name", "project_plans").put("entity", "project"));

        //  A plain text field cannot be a parent selector.
        BuildException e = rejected(op("set_form_scope")
                .put("form", "project_plans").put("field", "project_name"));
        assertTrue(e.getMessage().toLowerCase().contains("reference"), e.getMessage());

        //  Nor can a field the entity does not have, or a form that does not exist.
        assertTrue(rejected(op("set_form_scope").put("form", "project_plans")
                .put("field", "nonexistent")).getMessage().contains("nonexistent"));
        assertTrue(rejected(op("set_form_scope").put("form", "no_such_form")
                .put("field", "client")).getMessage().contains("no_such_form"));

        //  Same rule when the scope is given at definition time.
        assertTrue(rejected(op("define_form").put("name", "project_notes")
                .put("entity", "project").put("scope_field", "project_name"))
                .getMessage().toLowerCase().contains("reference"));
        assertNull(Catalog.get(db).forms.get("project_notes"));
    }

    @Test
    void theScopeIsPartOfTheDefinitionAndSoIsReplayed() throws Exception {
        apply("A CRUD screen for project tasks, client selected first.",
                op("define_form").put("name", "project_tasks").put("entity", "project")
                        .put("scope_field", "client"));

        //  The canonical description carries it, so two tenants built from the same
        //  script are only equal when the scope matches too.
        String described = CatalogJson.describe(Catalog.get(db));
        assertTrue(described.contains("form project_tasks"), described);
        assertTrue(described.contains("scope=client"), described);

        //  Replay into a fresh tenant reproduces the same screen.
        JSONObject script = ReplayService.exportScript(db, admin());
        String sourceCatalog = CatalogJson.describe(Catalog.get(db));
        TenantInfo copy = TenantProvisioner.createTenant(db, "sf2", "Scoped Form Copy", true);
        db.commit();
        TenantSchema.use(db, copy.getTenantId());
        try {
            ReplayService.applyScript(db, admin(), script);
            db.commit();
            assertEquals(sourceCatalog, CatalogJson.describe(Catalog.get(db)));
            assertEquals("client", Catalog.get(db).forms.get("project_tasks").scopeField);
        } finally {
            TenantSchema.use(db, source.getTenantId());
        }
    }

    // --------------------------------------------- compiling the user's English

    @Test
    void theInstructionsCompileToTheSelector() throws Exception {
        //  A fixed catalog of its own, so this test does not depend on what the
        //  other tests in this class have built.
        JSONObject catalog = new JSONObject()
                .put("entities", new JSONArray()
                        .put(new JSONObject().put("name", "client").put("fields", new JSONArray()
                                .put(field("client_name", "text"))))
                        .put(new JSONObject().put("name", "project").put("fields", new JSONArray()
                                .put(field("project_name", "text"))
                                .put(field("client", "reference").put("refEntity", "client")))))
                .put("forms", new JSONArray()
                        .put(new JSONObject().put("name", "projects").put("entity", "project")));

        //  The whole screen described in one go — the form AND the selector.
        JSONObject plan = MockBuildCompiler.compile(
                "I need a CRUD screen for these projects that works as follows: I first "
                + "select the client with a dropdown. I then have a grid that will show all "
                + "of the projects associated with the selected client. Add a button so I "
                + "can get to the screen.", catalog);
        JSONArray ops = plan.getJSONArray("ops");
        assertEquals("define_form", ops.getJSONObject(0).getString("op"));
        assertEquals("client", ops.getJSONObject(0).getString("scope_field"));
        assertEquals("add_nav_item", ops.getJSONObject(1).getString("op"));

        //  The correction afterwards, about a screen that already exists.
        JSONArray fix = MockBuildCompiler.compile(
                "On the project screen, the client selection must be the first thing the "
                + "user needs to select before anything on the screen will do anything. "
                + "The client selection is not on a popup.", catalog).getJSONArray("ops");
        assertEquals(1, fix.length());
        assertEquals("set_form_scope", fix.getJSONObject(0).getString("op"));
        assertEquals("projects", fix.getJSONObject(0).getString("form"));
        assertEquals("client", fix.getJSONObject(0).getString("field"));

        //  It reads as a build instruction, so Use mode points at Build mode.
        assertTrue(MockBuildCompiler.isBuildShaped(
                "the client selection must be the first thing selected"));
    }
}
