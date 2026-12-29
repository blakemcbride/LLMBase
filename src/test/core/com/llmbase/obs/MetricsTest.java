package com.llmbase.obs;

import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.TestDb;
import com.llmbase.llm.LlmClients;
import com.llmbase.retrieval.RetrievalService;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;
import com.llmbase.tool.ToolContext;
import com.llmbase.tool.ToolRegistry;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The observability counters — every LLM call (mock included, through the metering
 * decorator), retrieval assembly, and tool invocation shows up in the snapshot.
 */
class MetricsTest {

    private static Connection db;

    private static Actor reader() {
        return new Actor("metrics.reader", Set.of(Permissions.READ));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        TestDb.useTenant(db, TestDb.tenant2());
    }

    @AfterAll
    static void teardown() throws Exception {
        if (db != null) {
            db.commit();
            db.close();
        }
    }

    private static long llmCalls(JSONObject snap, String operation) {
        JSONArray arr = snap.getJSONArray("llm");
        for (int i = 0; i < arr.length(); i++)
            if (operation.equals(arr.getJSONObject(i).getString("operation")))
                return arr.getJSONObject(i).getLong("calls");
        return 0;
    }

    @Test
    void llmRetrievalAndToolActivityAreCounted() throws Exception {
        JSONObject before = Metrics.snapshot();
        long llmBefore = llmCalls(before, "classifyIntent");
        long searchesBefore = before.getJSONObject("retrieval").getLong("searches");

        //  One LLM call through the factory (metered even for the mock).
        LlmClients.get().classifyIntent("what is happening?", new JSONObject());
        //  One retrieval assembly.
        RetrievalService.assemble(db, reader(), "anything at all");
        //  One denied tool call (no permissions at all).
        Actor nobody = new Actor("metrics.nobody", Set.of());
        ToolRegistry.invoke(new ToolContext(db, nobody),
                "memory.remember", new JSONObject().put("scope", "user")
                        .put("key", "metrics_probe").put("value", "x"));
        db.commit();

        JSONObject after = Metrics.snapshot();
        assertEquals(llmBefore + 1, llmCalls(after, "classifyIntent"));
        assertEquals(searchesBefore + 1, after.getJSONObject("retrieval").getLong("searches"));
        boolean found = false;
        JSONArray tools = after.getJSONArray("tools");
        for (int i = 0; i < tools.length(); i++)
            if ("memory.remember".equals(tools.getJSONObject(i).getString("tool"))) {
                found = true;
                assertTrue(tools.getJSONObject(i).getLong("denied") >= 1);
            }
        assertTrue(found);
        //  The snapshot carries provider and latency fields for inspection.
        JSONArray llm = after.getJSONArray("llm");
        for (int i = 0; i < llm.length(); i++)
            if ("classifyIntent".equals(llm.getJSONObject(i).getString("operation"))) {
                assertEquals("mock", llm.getJSONObject(i).getString("provider"));
                assertTrue(llm.getJSONObject(i).has("avgMs"));
            }
    }
}
