package com.llmbase.agent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.security.Actor;
import com.llmbase.util.Json;

/**
 * Persistent conversation memory for the agent (the chat is NOT stateless): each
 * dialogue is an <code>llm_conversation</code> row owned by one user, and every user
 * message and agent answer is an append-only <code>llm_conversation_turn</code>.
 * Recent turns are fed back into the working context so the classifier can resolve
 * references ("it", "that case") and continue a request across turns, and the
 * conversation's metadata records which pieces of built-in system documentation
 * ({@link SystemKnowledge} topics) have already been delivered, so the agent does
 * not repeat its own introduction within one dialogue.
 * <br><br>
 * State is explicit, never hidden: everything here is a parameter or a database
 * row, so the consumers ({@link AgentOrchestrator}, {@link SystemKnowledge}) stay
 * deterministic — same inputs, same output.
 */
public final class ConversationService {

    private static final Logger logger = LogManager.getLogger(ConversationService.class);

    /** Most recent turns fed back to the classifier (rows, so user+agent pairs count as 2). */
    static final int MAX_TURNS = 12;
    /** Per-turn text cap in the fed-back history (characters). */
    static final int MAX_TURN_CHARS = 500;
    /** Total history cap in the fed-back history (characters). */
    static final int MAX_TOTAL_CHARS = 4000;

    private static final String DELIVERED_TOPICS = "deliveredTopics";

    private ConversationService() {}

    /**
     * Continue the caller's conversation, or start a new one.  A null, unknown, or
     * not-owned <code>conversationId</code> silently starts a fresh conversation (the
     * client always adopts the returned id) — a stale id after a restore or a
     * foreign id can never read another user's dialogue.
     */
    public static long resolveOrStart(Connection db, Actor actor, Long conversationId)
            throws Exception {
        if (conversationId != null) {
            Record conv = db.fetchOne("select * from llm_conversation where id = ?", conversationId);
            if (conv != null  &&  actor.getUsername().equals(conv.getString("created_by"))) {
                db.execute("update llm_conversation set last_activity_at = current_timestamp where id = ?",
                        conversationId);
                return conversationId;
            }
            logger.info("conversation " + conversationId + " not found or not owned by "
                    + actor.getUsername() + "; starting a new one");
        }
        Record conv = db.newRecord("llm_conversation");
        conv.set("created_by", actor.getUsername());
        return ((Number) conv.addRecordAutoInc()).longValue();
    }

    /**
     * Append one turn (append-only, like events).  <code>role</code> is
     * <code>user</code> or <code>agent</code>; <code>intent</code> is the classified intent of a
     * user turn (null for agent turns); <code>response</code> is the full structured
     * agent response (null for user turns).
     */
    public static void appendTurn(Connection db, long conversationId, String role, String text,
                                  String intent, JSONObject response) throws Exception {
        Record max = db.fetchOne("select coalesce(max(seq), 0) + 1 as n from llm_conversation_turn "
                + "where conversation_id = ?", conversationId);
        Record turn = db.newRecord("llm_conversation_turn");
        turn.set("conversation_id", conversationId);
        turn.set("seq", max.getInt("n"));
        turn.set("role", role);
        turn.set("message", text == null ? "" : text);
        if (intent != null)
            turn.set("intent", intent);
        if (response != null)
            turn.set("response_json", Json.toDb(response));
        turn.addRecord();
        db.execute("update llm_conversation set last_activity_at = current_timestamp where id = ?",
                conversationId);
    }

    /**
     * The most recent turns, oldest first, capped ({@link #MAX_TURNS} rows,
     * {@link #MAX_TURN_CHARS} per turn, {@link #MAX_TOTAL_CHARS} total) so prompt
     * size stays bounded.  Each element is <code>{role, message, intent?}</code> — the
     * shape the classify prompt documents as <code>conversationTurns</code>.
     */
    public static JSONArray recentTurns(Connection db, long conversationId) throws Exception {
        List<Record> rows = db.fetchAll("select role, message, intent from llm_conversation_turn "
                + "where conversation_id = ? order by seq desc limit " + MAX_TURNS, conversationId);
        List<JSONObject> kept = new ArrayList<>();
        int total = 0;
        for (Record row : rows) {   // newest first
            String message = row.getString("message");
            if (message == null)
                message = "";
            if (message.length() > MAX_TURN_CHARS)
                message = message.substring(0, MAX_TURN_CHARS) + "...";
            if (total + message.length() > MAX_TOTAL_CHARS)
                break;
            total += message.length();
            JSONObject turn = new JSONObject();
            turn.put("role", row.getString("role"));
            turn.put("message", message);
            String intent = row.getString("intent");
            if (intent != null)
                turn.put("intent", intent);
            kept.add(turn);
        }
        JSONArray out = new JSONArray();
        for (int i = kept.size() - 1; i >= 0; i--)   // back to chronological order
            out.put(kept.get(i));
        return out;
    }

    /**
     * The {@link SystemKnowledge} topics already delivered in this conversation
     * (recorded in the conversation's metadata).
     */
    public static Set<String> deliveredTopics(Connection db, long conversationId) throws Exception {
        Set<String> topics = new HashSet<>();
        Record conv = db.fetchOne("select metadata_json from llm_conversation where id = ?", conversationId);
        if (conv == null)
            return topics;
        JSONObject metadata = Json.parse(conv.getString("metadata_json"));
        if (metadata == null  ||  !metadata.has(DELIVERED_TOPICS))
            return topics;
        JSONArray list = metadata.getJSONArray(DELIVERED_TOPICS);
        for (int i = 0; i < list.length(); i++)
            topics.add(list.getString(i));
        return topics;
    }

    /**
     * Record {@link SystemKnowledge} topics as delivered in this conversation.
     */
    public static void addDeliveredTopics(Connection db, long conversationId, JSONArray topics) throws Exception {
        if (topics == null  ||  topics.length() == 0)
            return;
        Set<String> merged = deliveredTopics(db, conversationId);
        for (int i = 0; i < topics.length(); i++)
            merged.add(topics.getString(i));
        Record conv = db.fetchOne("select metadata_json from llm_conversation where id = ?", conversationId);
        JSONObject metadata = conv == null ? null : Json.parse(conv.getString("metadata_json"));
        if (metadata == null)
            metadata = new JSONObject();
        metadata.put(DELIVERED_TOPICS, new JSONArray(merged));
        db.execute("update llm_conversation set metadata_json = ? where id = ?",
                metadata.toString(), conversationId);
    }
}
