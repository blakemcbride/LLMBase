package com.llmbase.tool;

import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.TestDb;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;

import static org.junit.jupiter.api.Assertions.*;

class ToolRegistryTest {

    private static Connection db;

    private static Actor fullActor() {
        return new Actor("tooluser", Set.of(Permissions.READ, Permissions.WRITE));
    }

    private static ToolContext ctx(Actor actor) {
        return new ToolContext(db, actor);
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

    @Test
    void unknownToolFailsSafely() throws Exception {
        ToolResult r = ToolRegistry.invoke(ctx(fullActor()), "db.runSql", new JSONObject());
        assertFalse(r.isOk());
        assertTrue(r.getError().contains("Unknown tool"));
        db.commit();
        assertTrue(db.exists("select 1 from llm_tool_call where tool_name = 'db.runSql' and status = 'error'"));
    }

    @Test
    void invalidArgumentsAreRejectedWithoutSideEffects() throws Exception {
        JSONObject missing = new JSONObject();
        missing.put("scope", "user");
        missing.put("key", "no_value_given");    // value missing
        ToolResult r = ToolRegistry.invoke(ctx(fullActor()), "memory.remember", missing);
        assertFalse(r.isOk());
        assertTrue(r.getError().contains("missing required argument 'value'"));
        db.commit();
        assertFalse(db.exists("select 1 from llm_memory where mem_key = 'no_value_given'"));

        JSONObject unknown = new JSONObject();
        unknown.put("scope", "user");
        unknown.put("key", "sneaky");
        unknown.put("value", "x");
        unknown.put("sql", "drop table llm_memory");
        r = ToolRegistry.invoke(ctx(fullActor()), "memory.remember", unknown);
        assertFalse(r.isOk());
        assertTrue(r.getError().contains("unknown argument 'sql'"));
        db.commit();
        assertFalse(db.exists("select 1 from llm_memory where mem_key = 'sneaky'"));

        //  Business-rule failure inside the tool: bad scope value.
        JSONObject badScope = new JSONObject();
        badScope.put("scope", "galaxy");
        badScope.put("key", "bad_scope");
        badScope.put("value", "x");
        r = ToolRegistry.invoke(ctx(fullActor()), "memory.remember", badScope);
        assertFalse(r.isOk());
        assertTrue(r.getError().contains("scope must be"));
        db.commit();
    }

    @Test
    void missingPermissionBlocksExecutionAndIsRecorded() throws Exception {
        Actor nobody = new Actor("toolnobody", Set.of());
        JSONObject args = new JSONObject();
        args.put("scope", "user");
        args.put("key", "forbidden_memory");
        args.put("value", "x");
        ToolResult r = ToolRegistry.invoke(ctx(nobody), "memory.remember", args);
        assertFalse(r.isOk());
        assertTrue(r.getError().contains("Permission denied"));
        db.commit();
        assertTrue(db.exists("select 1 from llm_tool_call where actor = 'toolnobody' and status = 'denied'"));
        assertFalse(db.exists("select 1 from llm_memory where mem_key = 'forbidden_memory'"));

        //  Tenant scope re-checks the write permission INSIDE the tool.
        Actor readonly = new Actor("toolreadonly", Set.of(Permissions.READ));
        JSONObject tenantArgs = new JSONObject();
        tenantArgs.put("scope", "tenant");
        tenantArgs.put("key", "forbidden_tenant_memory");
        tenantArgs.put("value", "x");
        r = ToolRegistry.invoke(ctx(readonly), "memory.remember", tenantArgs);
        assertFalse(r.isOk());
        assertTrue(r.getError().contains("write permission"));
        db.commit();
        assertFalse(db.exists("select 1 from llm_memory where mem_key = 'forbidden_tenant_memory'"));
    }

    @Test
    void successfulToolWritesToolCallRowAndActsDeterministically() throws Exception {
        JSONObject args = new JSONObject();
        args.put("scope", "user");
        args.put("key", "Tool Made Me");
        args.put("value", "indeed");
        ToolResult r = ToolRegistry.invoke(ctx(fullActor()), "memory.remember", args);
        assertTrue(r.isOk());
        long memoryId = r.getData().getLong("memoryId");
        assertEquals("tool_made_me", r.getData().getString("key"));   // normalized
        db.commit();

        Record call = db.fetchOne("select * from llm_tool_call where tool_name = 'memory.remember' " +
                "and status = 'ok' order by id desc");
        assertNotNull(call);
        JSONObject recorded = new JSONObject(call.getString("result_json"));
        assertTrue(recorded.getBoolean("ok"));
        assertEquals(memoryId, recorded.getJSONObject("data").getLong("memoryId"));
        assertTrue(db.exists("select 1 from llm_memory where id = ?", memoryId));
    }

    @Test
    void toolCatalogIsPermissionFiltered() {
        //  The kernel ships exactly one registered tool; read permission is enough
        //  to see it (the tenant scope re-checks write inside the tool).
        Actor readonly = new Actor("cataloguser", Set.of(Permissions.READ));
        JSONArray forReadonly = ToolRegistry.list(readonly);
        assertEquals(1, forReadonly.length());
        assertEquals("memory.remember", forReadonly.getJSONObject(0).getString("name"));
        //  Catalog entries carry what the planner needs.
        JSONObject entry = forReadonly.getJSONObject(0);
        assertTrue(entry.has("name")  &&  entry.has("description")  &&  entry.has("argumentSchema"));

        //  No permissions, no catalog.
        Actor nobody = new Actor("catalognobody", Set.of());
        assertEquals(0, ToolRegistry.list(nobody).length());
    }
}
