package com.llmbase.agent;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.TestDb;
import com.llmbase.llm.MockLlmClient;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The chat is NOT stateless: dialogues persist as conversations with append-only
 * turns, recent turns ride into the working context, and the self-model does not
 * repeat its introduction within one conversation.
 */
class ConversationTest {

    private static Connection db;

    private static Actor user() {
        return new Actor("convuser", Set.of(Permissions.READ, Permissions.WRITE));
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
    void turnsArePersistedAcrossOneConversation() throws Exception {
        JSONObject r1 = AgentOrchestrator.handleUserMessage(db, user(),
                "What is this system?", null);
        db.commit();
        long convId = r1.getLong("conversation_id");
        JSONObject r2 = AgentOrchestrator.handleUserMessage(db, user(),
                "What can you do?", convId);
        db.commit();
        assertEquals(convId, r2.getLong("conversation_id"));

        List<Record> turns = db.fetchAll(
                "select * from llm_conversation_turn where conversation_id = ? order by seq", convId);
        assertEquals(4, turns.size());
        assertEquals("user", turns.get(0).getString("role"));
        assertEquals("agent", turns.get(1).getString("role"));
        assertEquals("user", turns.get(2).getString("role"));
        assertEquals("agent", turns.get(3).getString("role"));
        //  The user turn carries its classification; the agent turn carries the answer.
        assertEquals("system_question", turns.get(0).getString("intent"));
        assertTrue(turns.get(1).getString("message").contains("business system kernel"));
    }

    @Test
    void theOverviewIsNotRepeatedWithinAConversation() throws Exception {
        //  After "What is this system?", a follow-up system question matching no
        //  specific topic must not re-deliver the overview.
        JSONObject fixture = new JSONObject();
        fixture.put("intent", "system_question");
        MockLlmClient.register("classifyIntent", "rundown", fixture);

        JSONObject r1 = AgentOrchestrator.handleUserMessage(db, user(),
                "What is this system?", null);
        db.commit();
        long convId = r1.getLong("conversation_id");
        assertTrue(r1.getString("answer").contains("business system kernel"));

        JSONObject r2 = AgentOrchestrator.handleUserMessage(db, user(),
                "Give me the rundown.", convId);
        db.commit();
        String answer2 = r2.getString("answer");
        assertFalse(answer2.contains("business system kernel"));
        assertTrue(answer2.contains("registered tools available to you cover"));

        //  A fresh conversation still introduces the system.
        JSONObject r3 = AgentOrchestrator.handleUserMessage(db, user(),
                "Give me the rundown.", null);
        db.commit();
        assertTrue(r3.getString("answer").contains("business system kernel"));
    }

    @Test
    void staleOrForeignConversationIdsStartFresh() throws Exception {
        //  Unknown id: self-heals to a new conversation.
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user(),
                "What is a memory?", 999999999L);
        db.commit();
        long convId = r.getLong("conversation_id");
        assertNotEquals(999999999L, convId);

        //  Another user's id is never continued (their dialogue is never read).
        Actor other = new Actor("convintruder", Set.of(Permissions.READ));
        JSONObject r2 = AgentOrchestrator.handleUserMessage(db, other,
                "What is a memory?", convId);
        db.commit();
        assertNotEquals(convId, r2.getLong("conversation_id"));
    }

    @Test
    void recentTurnsAreCappedTruncatedAndChronological() throws Exception {
        long convId = ConversationService.resolveOrStart(db, user(), null);
        for (int i = 1; i <= 20; i++)
            ConversationService.appendTurn(db, convId, i % 2 == 1 ? "user" : "agent",
                    "turn " + i, null, null);
        ConversationService.appendTurn(db, convId, "user", "x".repeat(2000), null, null);
        db.commit();

        JSONArray turns = ConversationService.recentTurns(db, convId);
        assertTrue(turns.length() <= ConversationService.MAX_TURNS);
        //  Oldest first; the newest (long) message comes last, truncated.
        assertTrue(turns.getJSONObject(0).getString("message").startsWith("turn"));
        String newest = turns.getJSONObject(turns.length() - 1).getString("message");
        assertTrue(newest.startsWith("xxx"));
        assertTrue(newest.length() <= ConversationService.MAX_TURN_CHARS + 3);
    }

    @Test
    void conversationTurnsAreAppendOnly() throws Exception {
        long convId = ConversationService.resolveOrStart(db, user(), null);
        ConversationService.appendTurn(db, convId, "user", "hello", null, null);
        db.commit();
        assertThrows(Exception.class, () -> {
            db.execute("update llm_conversation_turn set message = 'tampered' "
                    + "where conversation_id = ?", convId);
            db.commit();
        });
        db.rollback();
    }
}
