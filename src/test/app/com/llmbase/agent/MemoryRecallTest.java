package com.llmbase.agent;

import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONObject;

import com.llmbase.TestDb;
import com.llmbase.llm.MockLlmClient;
import com.llmbase.memory.MemoryService;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;
import com.llmbase.tenant.TenantSchema;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Remembered generic information, two scopes: user-specific ("My name is Blake")
 * and tenant-global ("Our fiscal year is February to January").  Statements are
 * recognized, stored through the memory.remember tool, and recalled to answer
 * questions deterministically — no LLM required for any of it.
 */
class MemoryRecallTest {

    private static Connection db;

    private static Actor user() {
        return new Actor("memuser1", Set.of(Permissions.READ, Permissions.WRITE));
    }

    private static Actor colleague() {
        return new Actor("memuser2", Set.of(Permissions.READ));
    }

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

    @AfterEach
    void cleanFixtures() {
        MockLlmClient.clearFixtures();
    }

    @Test
    void userMemoryIsRememberedAndRecalled() throws Exception {
        //  The reported transcript: "My name is Blake." then "What is my name?"
        JSONObject r1 = AgentOrchestrator.handleUserMessage(db, user(), "My name is Blake.", null);
        db.commit();
        assertTrue(r1.getString("answer").contains("remember"));
        Record row = db.fetchOne("select * from llm_memory where scope = 'user' "
                + "and username = 'memuser1' and mem_key = 'name'");
        assertNotNull(row);
        assertEquals("Blake", row.getString("mem_value"));
        //  Stored through the tool registry, recorded like every action.
        assertTrue(db.exists("select 1 from llm_tool_call where tool_name = 'memory.remember' "
                + "and status = 'ok' and actor = 'memuser1'"));

        JSONObject r2 = AgentOrchestrator.handleUserMessage(db, user(), "What is my name?", null);
        db.commit();
        assertEquals("Your name is Blake.", r2.getString("answer"));
        assertEquals("memory", r2.getJSONArray("evidence").getJSONObject(0).getString("type"));
    }

    @Test
    void tenantMemoryIsSharedAcrossUsers() throws Exception {
        JSONObject r1 = AgentOrchestrator.handleUserMessage(db, user(),
                "Remember that our fiscal year is February to January.", null);
        db.commit();
        assertTrue(r1.getString("answer").contains("everyone"));
        assertTrue(db.exists("select 1 from llm_memory where scope = 'tenant' "
                + "and username is null and mem_key = 'fiscal_year'"));

        //  A different (read-only) user of the same tenant recalls it.
        JSONObject r2 = AgentOrchestrator.handleUserMessage(db, colleague(),
                "When does the fiscal year start?", null);
        db.commit();
        assertTrue(r2.getString("answer").contains("February to January"));
        assertTrue(r2.getString("answer").contains("organization"));
    }

    @Test
    void tenantMemoryRequiresWritePermission() throws Exception {
        JSONObject r = AgentOrchestrator.handleUserMessage(db, colleague(),
                "Our motto is quality first.", null);
        db.commit();
        assertTrue(r.getString("answer").contains("could not remember"));
        assertFalse(db.exists("select 1 from llm_memory where mem_key = 'motto'"));
    }

    @Test
    void restatingAKeyUpdatesItsValue() throws Exception {
        AgentOrchestrator.handleUserMessage(db, user(), "My favorite color is blue.", null);
        db.commit();
        AgentOrchestrator.handleUserMessage(db, user(), "My favorite color is green.", null);
        db.commit();
        assertEquals(1, db.fetchAll("select id from llm_memory where mem_key = 'favorite_color' "
                + "and username = 'memuser1'").size());
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user(),
                "What is my favorite color?", null);
        db.commit();
        assertEquals("Your favorite color is green.", r.getString("answer"));
    }

    @Test
    void userMemoriesAreInvisibleToOtherUsers() throws Exception {
        AgentOrchestrator.handleUserMessage(db, user(), "My desk number is 42.", null);
        db.commit();
        JSONObject r = AgentOrchestrator.handleUserMessage(db, colleague(),
                "What is my desk number?", null);
        db.commit();
        assertFalse(r.getString("answer").contains("42"));
    }

    @Test
    void relevanceBeatsRecencyAtScale() throws Exception {
        //  An old memory must stay recallable however many newer ones exist, while
        //  the loaded set stays bounded (the LLM context cannot be overloaded).
        AgentOrchestrator.handleUserMessage(db, user(),
                "Remember that our project codename is Aurora.", null);
        db.commit();
        for (int i = 1; i <= 80; i++)
            MemoryService.remember(db, user(), "tenant", "bulk_item_" + i, "entry " + i);
        db.commit();

        //  Bounded and relevance-first: the keyword hit leads, the cap holds.
        org.kissweb.json.JSONArray recalled = MemoryService.recall(db, user(),
                java.util.List.of("codename"));
        assertTrue(recalled.length() <= MemoryService.TOTAL_LIMIT);
        assertEquals("project_codename", recalled.getJSONObject(0).getString("key"));

        //  And the 80 newer rows do not push the old memory out of reach end-to-end.
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user(),
                "What is our project codename?", null);
        db.commit();
        assertTrue(r.getString("answer").contains("Aurora"));
    }

    @Test
    void longValuesAreTruncatedInTheContextCopy() throws Exception {
        MemoryService.remember(db, user(), "user", "long_note_to_self", "z".repeat(1000));
        db.commit();
        org.kissweb.json.JSONArray recalled = MemoryService.recall(db, user(),
                java.util.List.of("note"));
        JSONObject hit = null;
        for (int i = 0; i < recalled.length(); i++)
            if ("long_note_to_self".equals(recalled.getJSONObject(i).getString("key")))
                hit = recalled.getJSONObject(i);
        assertNotNull(hit);
        assertEquals(MemoryService.VALUE_CHARS + 3, hit.getString("value").length());
        assertTrue(hit.getString("value").endsWith("..."));
        //  Storage itself is untruncated.
        assertEquals(1000, db.fetchOne("select mem_value from llm_memory "
                + "where mem_key = 'long_note_to_self'").getString("mem_value").length());
    }

    @Test
    void forgettingGuardsOwnershipAndTenantWrite() throws Exception {
        long mine = MemoryService.remember(db, user(), "user", "forget_mine", "x");
        long tenants = MemoryService.remember(db, user(), "tenant", "forget_tenant", "y");
        db.commit();

        //  Another user can never touch my user-scoped memory.
        Exception e = assertThrows(Exception.class,
                () -> MemoryService.forget(db, colleague(), mine));
        assertTrue(e.getMessage().contains("your own"));

        //  A read-only user cannot forget tenant memory (the denial is audited).
        assertThrows(Exception.class, () -> MemoryService.forget(db, colleague(), tenants));
        db.rollback();
        assertTrue(db.exists("select 1 from llm_memory where id = ?", tenants));

        //  The owner forgets their own; a writer forgets the tenant's.
        MemoryService.forget(db, user(), mine);
        MemoryService.forget(db, user(), tenants);
        db.commit();
        assertFalse(db.exists("select 1 from llm_memory where id in (?, ?)", mine, tenants));
    }

    @Test
    void listShowsOwnAndTenantRowsOnly() throws Exception {
        MemoryService.remember(db, user(), "user", "list_mine", "a");
        MemoryService.remember(db, colleague(), "user", "list_theirs", "b");
        MemoryService.remember(db, user(), "tenant", "list_shared", "c");
        db.commit();
        org.kissweb.json.JSONArray rows = MemoryService.list(db, user());
        boolean sawMine = false, sawShared = false;
        for (int i = 0; i < rows.length(); i++) {
            String key = rows.getJSONObject(i).getString("mem_key");
            assertNotEquals("list_theirs", key);
            if ("list_mine".equals(key))
                sawMine = true;
            if ("list_shared".equals(key))
                sawShared = true;
        }
        assertTrue(sawMine  &&  sawShared);
    }

    @Test
    void mockClassifierRoutesMemoryStatements() {
        MockLlmClient mock = new MockLlmClient();
        JSONObject r = mock.classifyIntent("My name is Blake.", null);
        assertEquals("remember", r.getString("intent"));
        assertEquals("user", r.getString("scope"));
        assertEquals("name", r.getString("key"));
        assertEquals("Blake", r.getString("value"));
        assertEquals("tenant", mock.classifyIntent(
                "Remember that our fiscal year is February to January.", null).getString("scope"));
        //  Non-statement phrasings and questions are untouched.
        assertEquals("unknown", mock.classifyIntent(
                "Remember that fact: Quasar renewal is 2027-01-15", null).getString("intent"));
        assertEquals("question", mock.classifyIntent("What is my name?", null).getString("intent"));
    }

    @Test
    void statementParsingIsPreciseAndDeterministic() {
        JSONObject p = MemoryService.parseStatement("Please remember that my email signature is Best, Blake.");
        assertEquals("user", p.getString("scope"));
        assertEquals("email_signature", p.getString("key"));
        assertEquals("Best, Blake", p.getString("value"));
        assertNull(MemoryService.parseStatement("What is my name?"));
        assertNull(MemoryService.parseStatement("Add a note: kickoff is Monday"));
        assertNull(MemoryService.parseStatement(null));
    }
}
