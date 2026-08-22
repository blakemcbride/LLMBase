package com.llmbase.tool;

import org.kissweb.json.JSONObject;

/**
 * A narrow, typed, deterministic operation the agent may request.  Tools are the
 * only door through which the LLM acts: each has a JSON
 * argument schema (validated before execution), a required permission (checked
 * before execution), and its every invocation is recorded in <code>llm_tool_call</code>
 * and the audit trail.  There is deliberately no generic SQL or code-execution tool.
 */
public interface BusinessTool {

    /** Dotted tool name, e.g. <code>case.createCaseFile</code>. */
    String getName();

    /** One or two sentences the model reads when choosing tools. */
    String getDescription();

    /**
     * JSON-Schema (object) describing the arguments:
     * <code>{"type":"object","properties":{...},"required":[...]}</code>.
     * The supported subset is enforced by {@link ArgValidator}.
     */
    JSONObject getArgumentSchema();

    /** The permission required to execute this tool. */
    String getRequiredPermission();

    /**
     * Execute with already-validated arguments.  Business rejections return a
     * failure {@link ToolResult}; only infrastructure errors may throw.
     */
    ToolResult execute(ToolContext ctx, JSONObject args) throws Exception;
}
