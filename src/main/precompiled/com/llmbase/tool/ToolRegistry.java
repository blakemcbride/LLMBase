package com.llmbase.tool;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.security.Actor;
import com.llmbase.security.AuditService;
import com.llmbase.tool.tools.MemoryRememberTool;
import com.llmbase.util.Json;

/**
 * The controlled tool-execution mechanism: the only door through which the agent acts.
 * Every invocation — success, business failure, bad arguments, or permission denial —
 * is validated, permission-checked, recorded in <code>llm_tool_call</code>, and
 * audited.  Failures the model should see come back as failure {@link ToolResult}s,
 * never as invisible exceptions.  There is deliberately no generic SQL or
 * code-execution tool, and never will be.  Later phases register catalog-generated
 * tools here (LLMBase-Spec.md M9).
 */
public final class ToolRegistry {

    private static final Logger logger = LogManager.getLogger(ToolRegistry.class);

    private static final Map<String, BusinessTool> tools = new ConcurrentHashMap<>();

    static {
        register(new MemoryRememberTool());
    }

    private ToolRegistry() {}

    /**
     * Register a tool (initial tools self-register; later phases add theirs).
     */
    public static void register(BusinessTool tool) {
        tools.put(tool.getName(), tool);
    }

    public static BusinessTool get(String name) {
        return name == null ? null : tools.get(name);
    }

    /**
     * The STATIC tool catalog the acting user may invoke, in the shape the LLM
     * planner receives: <code>[{name, description, argumentSchema}]</code>.
     */
    public static JSONArray list(Actor actor) {
        JSONArray out = new JSONArray();
        tools.values().stream()
                .sorted((a, b) -> a.getName().compareTo(b.getName()))
                .filter(t -> actor.has(t.getRequiredPermission()))
                .forEach(t -> {
                    JSONObject j = new JSONObject();
                    j.put("name", t.getName());
                    j.put("description", t.getDescription());
                    j.put("argumentSchema", t.getArgumentSchema());
                    out.put(j);
                });
        return out;
    }

    /**
     * The full catalog for the connection's tenant: the static tools plus the
     * catalog-generated <code>app.*</code> tools of the BUILT application
     * (LLMBase-Spec.md M9).
     */
    public static JSONArray list(Connection db, Actor actor) throws Exception {
        JSONArray out = list(actor);
        for (BusinessTool t : com.llmbase.data.DynamicTools.all(db)) {
            if (!actor.has(t.getRequiredPermission()))
                continue;
            JSONObject j = new JSONObject();
            j.put("name", t.getName());
            j.put("description", t.getDescription());
            j.put("argumentSchema", t.getArgumentSchema());
            out.put(j);
        }
        return out;
    }

    /**
     * Invoke a tool: existence → argument validation → permission → execution, with an
     * <code>llm_tool_call</code> row and an audit entry recording the outcome whatever it is.
     */
    public static ToolResult invoke(ToolContext ctx, String toolName, JSONObject args) {
        Connection db = ctx.getDb();
        Actor actor = ctx.getActor();
        if (args == null)
            args = new JSONObject();

        BusinessTool tool = get(toolName);
        if (tool == null  &&  toolName != null  &&  toolName.startsWith("app."))
            //  Catalog-generated tools of the BUILT application (per tenant).
            try {
                tool = com.llmbase.data.DynamicTools.get(db, toolName);
            } catch (Exception e) {
                logger.error("Resolving dynamic tool " + toolName + " failed", e);
            }
        if (tool == null) {
            ToolResult r = ToolResult.failure("Unknown tool: " + toolName);
            record(ctx, toolName, args, r, "error");
            return r;
        }

        List<String> problems = ArgValidator.validate(tool.getArgumentSchema(), args);
        if (!problems.isEmpty()) {
            ToolResult r = ToolResult.failure("Invalid arguments for " + toolName + ": " + String.join("; ", problems));
            record(ctx, toolName, args, r, "error");
            return r;
        }

        if (!actor.has(tool.getRequiredPermission())) {
            ToolResult r = ToolResult.failure("Permission denied (" + tool.getRequiredPermission() + ") for tool " + toolName);
            record(ctx, toolName, args, r, "denied");
            AuditService.record(db, actor.getUsername(), "tool." + toolName, "tool", null,
                    null, "denied", null);
            return r;
        }

        try {
            ToolResult r = tool.execute(ctx, args);
            record(ctx, toolName, args, r, r.isOk() ? "ok" : "error");
            return r;
        } catch (Exception e) {
            logger.error("Tool " + toolName + " failed", e);
            ToolResult r = ToolResult.failure("Tool " + toolName + " failed: " + e.getMessage());
            record(ctx, toolName, args, r, "error");
            return r;
        }
    }

    /**
     * Write the <code>llm_tool_call</code> row (best-effort; a logging failure never masks
     * the tool result).
     */
    private static void record(ToolContext ctx, String toolName, JSONObject args, ToolResult result, String status) {
        //  The in-memory metrics are JVM-wide and visible to every tenant's
        //  administrators — so dynamic tool names (which carry one tenant's
        //  entity names) are collapsed to their generic shape.  The full name
        //  stays in the per-tenant llm_tool_call row below.
        String metricName = toolName != null  &&  toolName.startsWith("app.")
                ? "app.*" + toolName.substring(toolName.lastIndexOf('.'))
                : toolName;
        com.llmbase.obs.Metrics.recordTool(metricName, status);
        try {
            Record rec = ctx.getDb().newRecord("llm_tool_call");
            rec.set("tool_name", toolName);
            rec.set("arguments_json", Json.toDbOrEmpty(args));
            rec.set("result_json", result.toJson().toString());
            rec.set("status", status);
            rec.set("actor", ctx.getActor().getUsername());
            if (!result.isOk())
                rec.set("error_text", result.getError());
            rec.setDateTime("completed_at", new java.util.Date());
            rec.addRecord();
        } catch (Exception e) {
            logger.error("Could not record tool call " + toolName, e);
        }
    }
}
