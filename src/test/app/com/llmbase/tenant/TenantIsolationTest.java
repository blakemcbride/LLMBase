package com.llmbase.tenant;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.Config;
import com.llmbase.TestDb;
import com.llmbase.agent.AgentOrchestrator;
import com.llmbase.agent.ConversationService;
import com.llmbase.builder.BuildEngine;
import com.llmbase.builder.Identifiers;
import com.llmbase.catalog.Catalog;
import com.llmbase.data.DynamicDataService;
import com.llmbase.memory.MemoryService;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;
import com.llmbase.tool.ToolContext;
import com.llmbase.tool.ToolRegistry;
import com.llmbase.tool.ToolResult;

import static org.junit.jupiter.api.Assertions.*;

/**
 * CROSS-TENANT ISOLATION, proven in code (owner requirement 2026-07-23): no
 * tenant can see or change another tenant's data — structurally, because every
 * tenant lives in its own schema and every query runs unqualified against the
 * request connection's schema.  These tests drive two tenants (same entity
 * names, same record ids) through every kernel surface — dynamic data,
 * junctions, catalog, build log, tools, memories, conversations — and assert
 * that nothing crosses, plus the guard rails that keep it that way
 * (identifier sanitization, schema-name validation, the thread-local current
 * tenant, and the statement-cache refusal).
 */
class TenantIsolationTest {

    private static final String TEST_KEY = "yWyyllOK0Fev0mF8vRfjZHy0LU5R0Q3H4ZgQlSMxvKM=";

    private static Connection db;
    private static String t1;   // tenant "i1"
    private static String t2;   // tenant "i2"

    private static Actor admin() {
        return new Actor("iso", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        Config.setInstance(new Config(key ->
                "LlmBaseEncryptionKey".equals(key) ? TEST_KEY : null));
        TenantInfo a = TenantProvisioner.createTenant(db, "i1", "Isolation One", true);
        TenantInfo b = TenantProvisioner.createTenant(db, "i2", "Isolation Two", true);
        db.commit();
        TenantRegistry.load(db);
        TestDb.seedMockLlmSettings(db, a.getTenantId());
        TestDb.seedMockLlmSettings(db, b.getTenantId());
        t1 = a.getTenantId();
        t2 = b.getTenantId();
        Catalog.reset();

        //  The SAME entity name in both tenants — the strongest confusion case.
        for (String tid : new String[]{t1, t2}) {
            TenantSchema.use(db, tid);
            BuildEngine.applyInstruction(db, admin(), "asset entity", new JSONArray()
                    .put(new JSONObject().put("op", "define_entity").put("name", "asset")
                            .put("fields", new JSONArray()
                                    .put(new JSONObject().put("name", "name").put("type", "text")
                                            .put("required", true))
                                    .put(new JSONObject().put("name", "serial").put("type", "text")
                                            .put("encrypted", true)))));
            db.commit();
        }
        //  An entity only tenant 1 has.
        TenantSchema.use(db, t1);
        BuildEngine.applyInstruction(db, admin(), "secret entity", new JSONArray()
                .put(new JSONObject().put("op", "define_entity").put("name", "secret_thing")
                        .put("fields", new JSONArray().put(new JSONObject()
                                .put("name", "name").put("type", "text")))));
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

    private static void as(String tenantId) throws Exception {
        TestDb.useTenant(db, tenantId);
    }

    // ------------------------------------------------------------- data plane

    @Test
    void sameEntityNameSameIdsNeverCross() throws Exception {
        Actor actor = admin();
        as(t1);
        long id1 = DynamicDataService.save(db, actor, "asset", null, new JSONObject()
                .put("name", "T1 Laser").put("serial", "T1-SECRET"));
        db.commit();
        as(t2);
        long id2 = DynamicDataService.save(db, actor, "asset", null, new JSONObject()
                .put("name", "T2 Hammer").put("serial", "T2-SECRET"));
        db.commit();
        //  Fresh identity columns: the SAME record id exists in both tenants.
        assertEquals(id1, id2);

        //  Each tenant sees exactly its own row — by list and by the shared id.
        as(t1);
        JSONArray rows = DynamicDataService.list(db, actor, "asset", null);
        assertEquals(1, rows.length());
        assertEquals("T1 Laser", rows.getJSONObject(0).getString("name"));
        assertEquals("T1-SECRET", DynamicDataService.get(db, actor, "asset", id2).getString("serial"));

        as(t2);
        rows = DynamicDataService.list(db, actor, "asset", null);
        assertEquals(1, rows.length());
        assertEquals("T2 Hammer", rows.getJSONObject(0).getString("name"));
        assertEquals("T2-SECRET", DynamicDataService.get(db, actor, "asset", id1).getString("serial"));

        //  A write through the shared id lands ONLY in the acting tenant.
        DynamicDataService.save(db, actor, "asset", id1, new JSONObject().put("name", "T2 Renamed"));
        db.commit();
        as(t1);
        assertEquals("T1 Laser", DynamicDataService.get(db, actor, "asset", id1).getString("name"));
    }

    @Test
    void entitiesCatalogAndBuildLogAreInvisibleAcrossTenants() throws Exception {
        Actor actor = admin();
        //  Tenant 2 cannot address tenant 1's entity at all.
        as(t2);
        Exception e = assertThrows(Exception.class,
                () -> DynamicDataService.list(db, actor, "secret_thing", null));
        assertTrue(e.getMessage().contains("Unknown entity"));
        e = assertThrows(Exception.class,
                () -> DynamicDataService.save(db, actor, "secret_thing", null,
                        new JSONObject().put("name", "intruder")));
        assertTrue(e.getMessage().contains("Unknown entity"));
        assertNull(Catalog.get(db).entities.get("secret_thing"));

        //  The build logs are independent streams.
        as(t1);
        int seq1 = db.fetchOne("select coalesce(max(seq),0) n from app_build_log").getInt("n");
        as(t2);
        int seq2before = db.fetchOne("select coalesce(max(seq),0) n from app_build_log").getInt("n");
        as(t1);
        BuildEngine.applyInstruction(db, admin(), "t1-only build", new JSONArray()
                .put(new JSONObject().put("op", "define_lookup").put("name", "iso_lk")
                        .put("values", new JSONArray().put(new JSONObject().put("value", "x")))));
        db.commit();
        as(t2);
        assertEquals(seq2before, db.fetchOne("select coalesce(max(seq),0) n from app_build_log").getInt("n"));
        assertFalse(db.exists("select 1 from app_build_log where instruction_text = 't1-only build'"));
        as(t1);
        assertEquals(seq1 + 1, db.fetchOne("select coalesce(max(seq),0) n from app_build_log").getInt("n"));
    }

    @Test
    void dynamicToolsResolveOnlyTheActingTenantsCatalog() throws Exception {
        //  Tenant 2 invoking tenant 1's tool name: unknown tool, recorded as such.
        as(t2);
        ToolResult r = ToolRegistry.invoke(new ToolContext(db, admin()),
                "app.secret_thing.create", new JSONObject().put("name", "sneak"));
        assertFalse(r.isOk());
        assertTrue(r.getError().contains("Unknown tool"));
        db.commit();
        //  And the tool catalogs differ per tenant.
        boolean t2SeesSecret = ToolRegistry.list(db, admin()).toString().contains("secret_thing");
        assertFalse(t2SeesSecret);
        as(t1);
        assertTrue(ToolRegistry.list(db, admin()).toString().contains("app.secret_thing.create"));
    }

    // -------------------------------------------------- chat, memories, convos

    @Test
    void memoriesAndConversationsStayInTheirTenant() throws Exception {
        Actor actor = new Actor("iso_user", Set.of(Permissions.READ, Permissions.WRITE));
        as(t1);
        MemoryService.remember(db, actor, "tenant", "iso_battle_cry", "for the first tenant");
        long convId = ConversationService.resolveOrStart(db, actor, null);
        ConversationService.appendTurn(db, convId, "user", "t1 secret dialogue", null, null);
        db.commit();

        as(t2);
        //  The SAME user name in tenant 2 recalls nothing from tenant 1...
        JSONArray recalled = MemoryService.recall(db, actor,
                java.util.List.of("iso", "battle", "cry"));
        assertEquals(0, recalled.length());
        JSONObject answer = AgentOrchestrator.handleUserMessage(db, actor,
                "What is our iso battle cry?");
        db.commit();
        assertFalse(answer.getString("answer").contains("for the first tenant"));
        //  ...and replaying tenant 1's conversation id here can only ever reach
        //  THIS schema's conversations (the numeric id may coincide — identity
        //  columns start at 1 in every schema — but the rows are different
        //  tables entirely: none of tenant 1's dialogue is reachable).
        JSONObject reply = AgentOrchestrator.handleUserMessage(db, actor, "hello there?", convId);
        db.commit();
        long t2conv = reply.getLong("conversation_id");
        JSONArray turns = ConversationService.recentTurns(db, t2conv);
        for (int i = 0; i < turns.length(); i++)
            assertFalse(turns.getJSONObject(i).getString("message").contains("t1 secret dialogue"));
        assertFalse(db.exists("select 1 from llm_conversation_turn where message = 't1 secret dialogue'"));
        as(t1);
        assertTrue(db.exists("select 1 from llm_conversation_turn where message = 't1 secret dialogue'"));
    }

    // -------------------------------------------------------------- guard rails

    @Test
    void identifiersCanNeverNameAForeignSchema() {
        //  Sanitization strips every dot, so no built identifier can ever be
        //  schema-qualified ("otherschema.d_asset" is unreachable by construction).
        assertEquals("evil_d_asset", Identifiers.sanitize("evil.d_asset"));
        assertEquals("public_users", Identifiers.sanitize("public.users"));
        assertFalse(Identifiers.sanitize("a.b.c").contains("."));
        //  Schema names themselves accept only tenant ids and the fixed three.
        assertThrows(Exception.class, () -> TenantSchema.validated("d_asset; drop table x"));
        assertThrows(Exception.class, () -> TenantSchema.validated("information_schema"));
    }

    @Test
    void currentTenantIsThreadLocal() throws Exception {
        as(t1);
        assertEquals(t1, TenantRegistry.getCurrent().getTenantId());
        //  Another thread never inherits this request's tenant.
        AtomicReference<TenantInfo> seenByOtherThread = new AtomicReference<>(
                TenantRegistry.getById(t2));   // sentinel non-null
        Thread other = new Thread(() -> seenByOtherThread.set(TenantRegistry.getCurrent()));
        other.start();
        other.join();
        assertNull(seenByOtherThread.get());
    }

    @Test
    void statementCachingIsRefusedByCode() {
        //  Prepared-statement caching would pin statements to the schema they
        //  were prepared in; the connection preparer refuses to run requests
        //  when it is configured.
        assertNull(LlmBaseConnectionPreparer.statementCacheProblem(k -> null));
        assertNull(LlmBaseConnectionPreparer.statementCacheProblem(
                k -> "DatabaseMaxStatements".equals(k) ? "0" : null));
        String problem = LlmBaseConnectionPreparer.statementCacheProblem(
                k -> "DatabaseMaxStatements".equals(k) ? "500" : null);
        assertNotNull(problem);
        assertTrue(problem.contains("BREAKS schema-per-tenant isolation"));
        assertNotNull(LlmBaseConnectionPreparer.statementCacheProblem(
                k -> "DatabaseMaxStatementsPerConnection".equals(k) ? "25" : null));
    }
}
