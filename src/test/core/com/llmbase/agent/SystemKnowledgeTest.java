package com.llmbase.agent;

import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONObject;

import com.llmbase.TestDb;
import com.llmbase.llm.MockLlmClient;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The system must be able to understand itself: questions about the system, its
 * concepts, and its capabilities are answered from the built-in self-model — never
 * from unrelated retrieval hits.
 */
class SystemKnowledgeTest {

    private static Connection db;

    private static Actor user() {
        return new Actor("sysknowuser", Set.of(Permissions.READ, Permissions.WRITE));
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
    void whatIsThisSystemIsAnsweredFromSelfKnowledge() throws Exception {
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user(), "What is this system?");
        db.commit();
        String answer = r.getString("answer");
        assertTrue(answer.contains("business system kernel"));
        assertTrue(answer.contains("BUILT by instruction"));
        //  The evidence names the built-in documentation used, not tenant records.
        assertEquals("system", r.getJSONArray("evidence").getJSONObject(0).getString("type"));
    }

    @Test
    void conceptDefinitionsAreAnswered() throws Exception {
        JSONObject memoryAnswer = AgentOrchestrator.handleUserMessage(db, user(), "What is a memory?");
        db.commit();
        assertTrue(memoryAnswer.getString("answer").contains("two scopes"));

        JSONObject tenantAnswer = AgentOrchestrator.handleUserMessage(db, user(), "What is a tenant?");
        db.commit();
        assertTrue(tenantAnswer.getString("answer").contains("isolated workspace"));

        //  The builder's own concepts are part of the self-model (M6).
        JSONObject formAnswer = AgentOrchestrator.handleUserMessage(db, user(), "What is a form?");
        db.commit();
        assertTrue(formAnswer.getString("answer").contains("generic input screen"));

        JSONObject buildAnswer = AgentOrchestrator.handleUserMessage(db, user(),
                "How does build mode work?");
        db.commit();
        assertTrue(buildAnswer.getString("answer").contains("nothing happens until you press Apply"));

        JSONObject replayAnswer = AgentOrchestrator.handleUserMessage(db, user(),
                "What is a build script?");
        db.commit();
        assertTrue(replayAnswer.getString("answer").contains("replayed into"));
    }

    @Test
    void capabilitiesAreDerivedFromTheCallersToolCatalog() throws Exception {
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user(), "What can you do?");
        db.commit();
        String answer = r.getString("answer");
        //  The dynamic part lists the tool families this user's permissions allow —
        //  the system describing what it can actually do for THIS caller.
        assertTrue(answer.contains("registered tools available to you cover"));
        assertTrue(answer.contains("memory"));
    }

    @Test
    void mockClassifierRoutesSystemQuestions() {
        MockLlmClient mock = new MockLlmClient();
        assertEquals("system_question", mock.classifyIntent("What is this system?", null).getString("intent"));
        assertEquals("system_question", mock.classifyIntent("What is a memory?", null).getString("intent"));
        assertEquals("system_question", mock.classifyIntent("What can you do?", null).getString("intent"));
        assertEquals("system_question", mock.classifyIntent("How do permissions work?", null).getString("intent"));
        assertEquals("system_question", mock.classifyIntent(
                "What business functions does it support?", null).getString("intent"));
        //  Data questions and statements are untouched.
        assertEquals("question", mock.classifyIntent("What is going on with Quasar?", null).getString("intent"));
        assertEquals("remember", mock.classifyIntent("My name is Blake.", null).getString("intent"));
    }

    @Test
    void plainQuestionIntentFallsBackToSelfKnowledge() throws Exception {
        //  A real provider may classify "What is a tenant?" as a plain question;
        //  the self-model must still answer it.
        JSONObject fixture = new JSONObject();
        fixture.put("intent", "question");
        MockLlmClient.register("classifyIntent", "tenant", fixture);
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user(), "What is a tenant?");
        db.commit();
        String answer = r.getString("answer");
        assertTrue(answer.contains("isolated workspace"));
    }

    @Test
    void unknownIntentStillAnswersSystemQuestions() throws Exception {
        //  With a real provider down, classification degrades to "unknown" — the
        //  self-model must still answer questions about the system (no LLM needed).
        JSONObject fixture = new JSONObject();
        fixture.put("intent", "unknown");
        MockLlmClient.register("classifyIntent", "audit", fixture);
        JSONObject r = AgentOrchestrator.handleUserMessage(db, user(), "What is an audit trail?");
        db.commit();
        assertTrue(r.getString("answer").contains("audit trail"));
        assertFalse(r.getString("answer").contains("I'm not sure what you'd like me to do"));
    }

    @Test
    void selfQuestionDetectionIsPrecise() {
        assertTrue(SystemKnowledge.isSystemQuestion("What is this system?"));
        assertTrue(SystemKnowledge.isSystemQuestion("what does a memory mean"));
        assertTrue(SystemKnowledge.isSystemQuestion("What business functions does it support?"));
        assertTrue(SystemKnowledge.isSystemQuestion("Who are you?"));
        assertTrue(SystemKnowledge.isSystemQuestion("help"));
        assertFalse(SystemKnowledge.isSystemQuestion("What is the flurbon resonance of Xyzzt Prime?"));
        assertFalse(SystemKnowledge.isSystemQuestion("My name is Blake."));
        assertFalse(SystemKnowledge.isSystemQuestion(null));
    }
}
