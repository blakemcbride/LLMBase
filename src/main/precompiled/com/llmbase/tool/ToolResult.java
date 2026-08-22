package com.llmbase.tool;

import org.kissweb.json.JSONObject;

/**
 * The deterministic result of a tool call.  Failures a model should see (bad
 * arguments, missing permission, business rejections) come back as
 * <code>ok=false</code> results — never as exceptions the agent can't observe.
 */
public final class ToolResult {

    private final boolean ok;
    private final JSONObject data;
    private final String summary;   // one human-readable line
    private final String error;     // set when !ok

    private ToolResult(boolean ok, JSONObject data, String summary, String error) {
        this.ok = ok;
        this.data = data == null ? new JSONObject() : data;
        this.summary = summary;
        this.error = error;
    }

    public static ToolResult success(JSONObject data, String summary) {
        return new ToolResult(true, data, summary, null);
    }

    public static ToolResult failure(String error) {
        return new ToolResult(false, null, null, error);
    }

    public boolean isOk() {
        return ok;
    }

    public JSONObject getData() {
        return data;
    }

    public String getSummary() {
        return summary;
    }

    public String getError() {
        return error;
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        json.put("ok", ok);
        json.put("data", data);
        if (summary != null)
            json.put("summary", summary);
        if (error != null)
            json.put("error", error);
        return json;
    }
}
