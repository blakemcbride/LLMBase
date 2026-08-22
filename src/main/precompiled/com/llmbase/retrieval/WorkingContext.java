package com.llmbase.retrieval;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

/**
 * Everything assembled for one agent request: the user message, the acting user,
 * their permissions and tool catalog, the conversation's recent turns, and the
 * remembered information (memories) the answer may be grounded in.  Serialized with
 * {@link #toJson()} for prompt assembly; the same records become the evidence the UI
 * shows.
 */
public final class WorkingContext {

    private String userMessage;
    private String username;
    private JSONArray permissions = new JSONArray();
    private JSONArray availableTools = new JSONArray();
    private Long conversationId;                          // the persistent dialogue this request continues
    private JSONArray conversationTurns = new JSONArray();// recent turns, oldest first: {role, message, intent?}
    private JSONArray memories = new JSONArray();         // remembered info: {id, scope: user|tenant, key, value}
    private JSONObject application = new JSONObject();    // the BUILT app's catalog (entities/fields), for planning

    public String getUserMessage() { return userMessage; }
    public void setUserMessage(String v) { userMessage = v; }

    public String getUsername() { return username; }
    public void setUsername(String v) { username = v; }

    public JSONArray getPermissions() { return permissions; }
    public void setPermissions(JSONArray v) { permissions = v; }

    public JSONArray getAvailableTools() { return availableTools; }
    public void setAvailableTools(JSONArray v) { availableTools = v; }

    public Long getConversationId() { return conversationId; }
    public void setConversationId(Long v) { conversationId = v; }

    public JSONArray getConversationTurns() { return conversationTurns; }
    public void setConversationTurns(JSONArray v) { conversationTurns = v == null ? new JSONArray() : v; }

    public JSONArray getMemories() { return memories; }
    public void setMemories(JSONArray v) { memories = v == null ? new JSONArray() : v; }

    public JSONObject getApplication() { return application; }
    public void setApplication(JSONObject v) { application = v == null ? new JSONObject() : v; }

    /**
     * The context as one JSON object (the shape the prompts receive).
     */
    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        json.put("userMessage", userMessage);
        json.put("username", username);
        json.put("permissions", permissions);
        json.put("availableTools", availableTools);
        json.put("conversationTurns", conversationTurns);
        json.put("memories", memories);
        json.put("application", application);
        return json;
    }
}
