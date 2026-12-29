package com.llmbase.memory;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.restServer.MainServlet;

import com.llmbase.TestDb;
import com.llmbase.llm.LlmException;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;
import com.llmbase.tenant.TenantRegistry;
import com.llmbase.tenant.TenantSchema;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Semantic (vector) memory recall over pgvector (tenant V020): cosine ordering,
 * the per-user visibility rule, stale-embedding invalidation on update, and
 * degradation without a query vector.  All deterministic — embeddings are
 * hand-written vectors, nothing talks to a live provider (the embed-on-write and
 * reindex paths follow the same pattern the document pipeline uses).
 */
class MemoryVectorTest {

    private static Connection db;

    private static Actor owner() {
        return new Actor("vmemuser", Set.of(Permissions.READ, Permissions.WRITE));
    }

    private static Actor other() {
        return new Actor("vmemother", Set.of(Permissions.READ, Permissions.WRITE));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
    }

    @AfterAll
    static void teardown() throws Exception {
        if (db != null)
            db.close();
    }

    @AfterEach
    void cleanup() throws Exception {
        TenantRegistry.clearCurrent();
        MainServlet.putEnvironment("LlmBaseVectorEnabled", "false");
        db.rollback();
        TestDb.useTenant(db, TestDb.tenant2());
        db.execute("delete from llm_memory where created_by in ('vmemuser', 'vmemother')");
        db.commit();
        TenantSchema.reset(db);
        //  reindexRequiresAConfiguredProvider deletes llm_settings — restore the
        //  standard seeded settings for whoever runs next.
        TestDb.seedMockLlmSettings(db, TestDb.tenant2());
    }

    private static void setEmbedding(long id, String vector) throws Exception {
        db.execute("update llm_memory set embedding = ?::public.vector where id = ?", vector, id);
    }

    @Test
    void semanticRecallFindsParaphraseAndRespectsOwnership() throws Exception {
        TestDb.useTenant(db, TestDb.tenant2());
        long fiscal = MemoryService.remember(db, owner(), "tenant", "fiscal_year_vm", "February to January");
        long nickname = MemoryService.remember(db, owner(), "user", "nickname_vm", "Smoky");
        long secret = MemoryService.remember(db, other(), "user", "secret_vm", "hidden");
        setEmbedding(fiscal, "[1,0,0]");
        setEmbedding(nickname, "[0.9,0.1,0]");
        setEmbedding(secret, "[0.95,0.05,0]");
        db.commit();

        //  A paraphrase question: no keyword overlap, only the query vector matches.
        JSONArray recalled = MemoryService.recall(db, owner(), List.of("zzzz"), new double[]{1, 0, 0});
        assertEquals("fiscal_year_vm", recalled.getJSONObject(0).getString("key"));
        //  Similarity hits carry the vector marker (answer composition treats them
        //  as grounding for the LLM, not as exact matches).
        assertEquals("vector", recalled.getJSONObject(0).getString("retrieval"));
        boolean sawNickname = false;
        for (int i = 0; i < recalled.length(); i++) {
            assertNotEquals("secret_vm", recalled.getJSONObject(i).getString("key"));
            if ("nickname_vm".equals(recalled.getJSONObject(i).getString("key")))
                sawNickname = true;
        }
        //  Own user-scoped rows are semantically recallable; another user's never are.
        assertTrue(sawNickname);

        //  Keyword hits still lead when both match.
        JSONArray mixed = MemoryService.recall(db, owner(), List.of("nickname"), new double[]{1, 0, 0});
        assertEquals("nickname_vm", mixed.getJSONObject(0).getString("key"));
    }

    @Test
    void updatingAMemoryDropsItsStaleEmbedding() throws Exception {
        TestDb.useTenant(db, TestDb.tenant2());
        long id = MemoryService.remember(db, owner(), "tenant", "stale_vm", "old value");
        setEmbedding(id, "[1,0,0]");
        db.commit();
        //  The old vector describes the old value — the update must not keep it.
        MemoryService.remember(db, owner(), "tenant", "stale_vm", "new value");
        db.commit();
        assertNull(db.fetchOne("select embedding from llm_memory where id = ?", id)
                .getString("embedding"));
        assertEquals("new value", db.fetchOne("select mem_value from llm_memory where id = ?", id)
                .getString("mem_value"));
    }

    @Test
    void recallDegradesToKeywordWithoutAQueryVector() throws Exception {
        TestDb.useTenant(db, TestDb.tenant2());
        MemoryService.remember(db, owner(), "tenant", "shipping_policy_vm", "two business days");
        db.commit();
        JSONArray recalled = MemoryService.recall(db, owner(), List.of("shipping"), null);
        assertEquals("shipping_policy_vm", recalled.getJSONObject(0).getString("key"));
    }

    @Test
    void reindexRequiresAConfiguredProvider() throws Exception {
        TestDb.useTenant(db, TestDb.tenant2());
        db.execute("delete from llm_settings");
        db.commit();
        assertThrows(LlmException.class, () -> MemoryService.reindexAll(db));
    }
}
