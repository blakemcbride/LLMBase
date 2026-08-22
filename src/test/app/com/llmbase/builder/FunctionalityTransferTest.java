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
import com.llmbase.agent.ConversationService;
import com.llmbase.catalog.Catalog;
import com.llmbase.catalog.CatalogJson;
import com.llmbase.data.DynamicDataService;
import com.llmbase.memory.MemoryService;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;
import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantProvisioner;
import com.llmbase.tenant.TenantRegistry;
import com.llmbase.tenant.TenantSchema;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Functionality transfer WITHOUT data (owner requirement 2026-07-23): one
 * tenant's built application moves to another through the exported build
 * script, which carries the application definition and the build conversation
 * — and provably NONE of the tenant's records, memories, or dialogue.
 */
class FunctionalityTransferTest {

    private static final String TEST_KEY = "za2VYsYuBpJmbnvv3ez+n/1CBI+ez3ep7RwfXR4pieI=";

    private static Connection db;
    private static String sourceId;

    private static Actor admin() {
        return new Actor("xfer", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        Config.setInstance(new Config(key ->
                "LlmBaseEncryptionKey".equals(key) ? TEST_KEY : null));
        TenantInfo src = TenantProvisioner.createTenant(db, "f1", "Transfer Source", true);
        db.commit();
        TenantRegistry.load(db);
        sourceId = src.getTenantId();
        TenantSchema.use(db, sourceId);
        Catalog.reset();

        //  A real application: lookup, two entities (encrypted field, lookup
        //  field, reference is implied by the relationship), form, nav.
        BuildEngine.applyInstruction(db, admin(), "vault app", new JSONArray()
                .put(new JSONObject().put("op", "define_lookup").put("name", "vault_status")
                        .put("values", new JSONArray()
                                .put(new JSONObject().put("value", "open"))
                                .put(new JSONObject().put("value", "sealed"))))
                .put(new JSONObject().put("op", "define_entity").put("name", "vault")
                        .put("fields", new JSONArray()
                                .put(new JSONObject().put("name", "name").put("type", "text")
                                        .put("required", true))
                                .put(new JSONObject().put("name", "combination").put("type", "text")
                                        .put("encrypted", true))
                                .put(new JSONObject().put("name", "status").put("type", "lookup")
                                        .put("lookup", "vault_status"))))
                .put(new JSONObject().put("op", "define_entity").put("name", "guard")
                        .put("fields", new JSONArray().put(new JSONObject()
                                .put("name", "name").put("type", "text").put("required", true))))
                .put(new JSONObject().put("op", "define_relationship").put("name", "vault_guard")
                        .put("from", "vault").put("to", "guard"))
                .put(new JSONObject().put("op", "define_form").put("name", "vaults")
                        .put("entity", "vault"))
                .put(new JSONObject().put("op", "add_nav_item").put("form", "vaults")));
        db.commit();

        //  ...and real tenant DATA of every kind the export must NOT carry.
        Actor actor = admin();
        long vaultId = DynamicDataService.save(db, actor, "vault", null, new JSONObject()
                .put("name", "Fort Knox Replica")
                .put("combination", "36-24-36-SECRET")
                .put("status", "sealed"));
        long guardId = DynamicDataService.save(db, actor, "guard", null,
                new JSONObject().put("name", "Gus TheGuard"));
        db.commit();
        DynamicDataService.junctionSet(db, actor, "vault_guard", vaultId,
                java.util.List.of(guardId));
        MemoryService.remember(db, actor, "tenant", "vault_motto", "loose lips sink ships");
        long convId = ConversationService.resolveOrStart(db, actor, null);
        ConversationService.appendTurn(db, convId, "user", "private vault dialogue", null, null);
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
    void theExportCarriesTheFunctionalityAndProvablyNoData() throws Exception {
        TenantSchema.use(db, sourceId);
        String script = ReplayService.exportScript(db, admin()).toString();

        //  The functionality is all there...
        assertTrue(script.contains("vault"));
        assertTrue(script.contains("combination"));
        assertTrue(script.contains("sealed"));          // lookup CHOICES are functionality
        assertTrue(script.contains("vault_guard"));

        //  ...and not one record, memory, or dialogue fragment.
        assertFalse(script.contains("Fort Knox Replica"));
        assertFalse(script.contains("36-24-36-SECRET"));
        assertFalse(script.contains("Gus TheGuard"));
        assertFalse(script.contains("loose lips"));
        assertFalse(script.contains("private vault dialogue"));
        assertFalse(script.contains("$KC1$"));          // no ciphertext either
    }

    @Test
    void anExistingTenantReceivesTheFunctionalityEmpty() throws Exception {
        TenantSchema.use(db, sourceId);
        JSONObject script = ReplayService.exportScript(db, admin());
        String sourceCatalog = CatalogJson.describe(Catalog.get(db));

        //  The receiving tenant already EXISTS, with its own user and memory —
        //  it just has not built anything.
        TenantInfo dst = TenantProvisioner.createTenant(db, "f2", "Transfer Target", true,
                "dstboss", "dstpw1234");
        db.commit();
        TenantRegistry.load(db);
        TenantSchema.use(db, dst.getTenantId());
        Actor actor = admin();
        MemoryService.remember(db, actor, "tenant", "target_motto", "we were here first");
        db.commit();

        int applied = ReplayService.importScript(db, actor, script, "exact");
        assertTrue(applied > 0);

        //  Identical functionality...
        assertEquals(sourceCatalog, CatalogJson.describe(Catalog.get(db)));
        //  ...with EMPTY tables...
        assertEquals(0L, (long) db.fetchOne("select count(*) n from d_vault").getLong("n"));
        assertEquals(0L, (long) db.fetchOne("select count(*) n from d_guard").getLong("n"));
        assertEquals(0L, (long) db.fetchOne("select count(*) n from d_vault_guard").getLong("n"));
        assertFalse(db.exists("select 1 from llm_memory where mem_key = 'vault_motto'"));
        //  ...its own pre-existing state intact...
        assertTrue(db.exists("select 1 from users where user_name = 'dstboss'"));
        assertTrue(db.exists("select 1 from llm_memory where mem_key = 'target_motto'"));
        //  ...and it works: enter a record, encrypted round-trip included.
        long id = DynamicDataService.save(db, actor, "vault", null, new JSONObject()
                .put("name", "Target Vault").put("combination", "1-2-3")
                .put("status", "open"));
        db.commit();
        assertEquals("1-2-3", DynamicDataService.get(db, actor, "vault", id)
                .getString("combination"));

        //  The source kept everything.
        TenantSchema.use(db, sourceId);
        Record still = db.fetchOne("select count(*) n from d_vault");
        assertEquals(1L, (long) still.getLong("n"));
    }

    @Test
    void aTenantThatHasBuiltCannotImport() throws Exception {
        TenantSchema.use(db, sourceId);
        JSONObject script = ReplayService.exportScript(db, admin());
        //  The source itself has a build history — importing on top is refused
        //  (merging catalogs is not a thing; a fresh application receives it).
        BuildException e = assertThrows(BuildException.class,
                () -> ReplayService.importScript(db, admin(), script, "exact"));
        assertTrue(e.getMessage().contains("fresh application"));
        db.rollback();
    }
}
