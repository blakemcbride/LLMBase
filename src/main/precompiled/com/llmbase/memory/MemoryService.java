package com.llmbase.memory;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.llm.Embeddings;
import com.llmbase.llm.LlmException;
import com.llmbase.llm.TenantLlmSettings;
import com.llmbase.retrieval.VectorIndexService;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;

/**
 * Remembered generic information (<code>llm_memory</code>), in two scopes:
 * <ul>
 *   <li><b>user</b> — belongs to one logged-in user of the tenant ("My name is Blake");
 *       recalled only for that user;</li>
 *   <li><b>tenant</b> — global to the whole tenant ("Our fiscal year is February to
 *       January"); recalled for every user of the tenant.</li>
 * </ul>
 * Distinct from facts: a fact is an assertion about a business <i>entity</i> with a
 * verification workflow; memory is generic key-value information with no entity
 * subject.  Memory is mutable by design — restating a key updates its value (the
 * natural way to correct "My name is Blake" to "My name is Blake McBride").
 * Writes go through the <code>memory.remember</code> tool, never directly from the LLM.
 */
public final class MemoryService {

    private static final Logger logger = LogManager.getLogger("llmbase.vector");

    /**
     * Recall is relevance-first so the loaded set stays small however many
     * memories exist: keyword hits are searched in SQL over ALL rows (an old
     * memory is always recallable), and only a thin recency tail rides along as
     * ambient personalization.  Every value is truncated for the context copy.
     */
    public static final int RELEVANT_LIMIT = 10;   // keyword hits loaded per scope
    public static final int SEMANTIC_LIMIT = 6;    // vector hits loaded (both scopes, when configured)
    public static final int AMBIENT_LIMIT = 5;     // newest rows loaded per scope regardless of keywords
    public static final int TOTAL_LIMIT = 20;      // hard cap on memories entering the context
    public static final int VALUE_CHARS = 240;     // per-value cap in the context copy (storage is unbounded)

    //  "(please) (remember (that)) my|our <key> is <value>" — the deterministic
    //  statement shape shared by the mock classifier and the orchestrator's
    //  fallback when a real classifier omits key/value.  Anchored at the start, so
    //  questions ("What is my name?") never match.
    private static final Pattern STATEMENT = Pattern.compile(
            "^(?:please\\s+)?(?:remember\\s+(?:that\\s+)?)?(my|our)\\s+(.+?)\\s+is\\s+(.+?)\\s*[.!]?\\s*$",
            Pattern.CASE_INSENSITIVE);

    private MemoryService() {}

    /**
     * Store (or update) one remembered item.  For scope <code>user</code> the item
     * belongs to the acting user; for scope <code>tenant</code> it is global to the
     * tenant.  The key is normalized (lowercase snake_case); an existing key in the
     * same scope is updated in place.  Returns the row id.
     */
    public static long remember(Connection db, Actor actor, String scope, String key,
                                String value) throws Exception {
        String normalizedKey = normalizeKey(key);
        String username = "user".equals(scope) ? actor.getUsername() : null;
        Record existing = find(db, scope, username, normalizedKey);
        long id;
        if (existing != null) {
            //  The old embedding describes the old value — drop it with the update;
            //  indexMemory below re-embeds (or a later reindex does).
            db.execute("update llm_memory set mem_value = ?, embedding = null, "
                    + "updated_at = current_timestamp where id = ?", value, existing.getLong("id"));
            id = existing.getLong("id");
        } else {
            Record rec = db.newRecord("llm_memory");
            rec.set("scope", scope);
            if (username != null)
                rec.set("username", username);
            rec.set("mem_key", normalizedKey);
            rec.set("mem_value", value);
            rec.set("created_by", actor.getUsername());
            id = ((Number) rec.addRecordAutoInc()).longValue();
        }
        indexMemory(db, id, normalizedKey, value);
        return id;
    }

    /**
     * Embed one memory for semantic recall (the write hook, mirroring
     * {@link VectorIndexService#indexDocument}).  A no-op when vector features are
     * off for the tenant; never throws — an embedding failure is logged, the memory
     * stays fully recallable by keyword, and a later reindex picks it up.
     */
    private static void indexMemory(Connection db, long id, String key, String value) {
        try {
            if (!VectorIndexService.isAvailable(db))
                return;
            double[] vector = Embeddings.embed(TenantLlmSettings.load(db), embedText(key, value));
            db.execute("update llm_memory set embedding = ?::public.vector where id = ?",
                    VectorIndexService.toVectorLiteral(vector), id);
        } catch (Exception e) {
            logger.error("Embedding memory " + id + " failed; it stays keyword-recallable", e);
        }
    }

    /**
     * Re-embed every memory in the tenant (the admin reindex action, alongside
     * {@link VectorIndexService#reindexAll}).  Returns the number of memories
     * embedded; throws when the tenant has no valid embeddings configuration (the
     * admin asked explicitly, so the real error is reported).
     */
    public static int reindexAll(Connection db) throws Exception {
        TenantLlmSettings s = TenantLlmSettings.load(db);
        if (s == null  ||  s.getEmbeddingProvider().isEmpty())
            throw new LlmException("No embeddings provider is configured");
        java.util.List<String> problems = s.validateEmbeddings();
        if (!problems.isEmpty())
            throw new LlmException(String.join("; ", problems));
        java.util.List<Record> rows = db.fetchAll("select id, mem_key, mem_value from llm_memory order by id");
        int n = 0;
        for (Record row : rows) {
            double[] vector = Embeddings.embed(s, embedText(row.getString("mem_key"), row.getString("mem_value")));
            db.execute("update llm_memory set embedding = ?::public.vector where id = ?",
                    VectorIndexService.toVectorLiteral(vector), row.getLong("id"));
            n++;
        }
        db.commit();
        return n;
    }

    /** The text a memory is embedded as: "fiscal year: February to January". */
    private static String embedText(String key, String value) {
        return key.replace('_', ' ') + ": " + value;
    }

    private static Record find(Connection db, String scope, String username, String key) throws Exception {
        if (username == null)
            return db.fetchOne("select * from llm_memory where scope = ? and username is null "
                    + "and lower(mem_key) = ?", scope, key);
        return db.fetchOne("select * from llm_memory where scope = ? and username = ? "
                + "and lower(mem_key) = ?", scope, username, key);
    }

    /**
     * The memories worth loading for one message, with no query embedding
     * (keyword + ambient only).  See {@link #recall(Connection, Actor,
     * java.util.List, double[])}.
     */
    public static JSONArray recall(Connection db, Actor actor,
                                   java.util.List<String> keywords) throws Exception {
        return recall(db, actor, keywords, null);
    }

    /**
     * The memories worth loading for one message: keyword-relevant rows first
     * (matched in SQL over the user's own user-scoped rows and all tenant-scoped
     * rows — the whole table, so an old memory is always recallable), then semantic
     * hits when a query embedding is supplied (paraphrase questions that share no
     * words with the memory), then the newest few of each scope as ambient
     * personalization.  Deduplicated, most-relevant first, capped at
     * {@link #TOTAL_LIMIT}, values truncated to {@link #VALUE_CHARS}.  Shape:
     * <code>[{id, scope, key, value}]</code> — loaded into the working context as
     * <code>memories</code>.
     *
     * @param queryVector the request's shared query embedding
     *        ({@link VectorIndexService#embedQuery}), or null when vector features
     *        are off — recall then degrades to keyword + ambient
     */
    public static JSONArray recall(Connection db, Actor actor, java.util.List<String> keywords,
                                   double[] queryVector) throws Exception {
        java.util.LinkedHashMap<Long, JSONObject> selected = new java.util.LinkedHashMap<>();
        if (keywords != null  &&  !keywords.isEmpty()) {
            collect(selected, relevant(db, "user", actor.getUsername(), keywords), false);
            collect(selected, relevant(db, "tenant", null, keywords), false);
        }
        if (queryVector != null)
            collect(selected, semantic(db, actor.getUsername(), queryVector), true);
        collect(selected, newest(db, "user", actor.getUsername()), false);
        collect(selected, newest(db, "tenant", null), false);
        JSONArray out = new JSONArray();
        for (JSONObject m : selected.values()) {
            if (out.length() >= TOTAL_LIMIT)
                break;
            out.put(m);
        }
        return out;
    }

    /**
     * The embedded rows closest to the query vector — the caller's own user-scoped
     * rows and all tenant-scoped rows, never another user's (the same visibility
     * rule every recall path applies).
     */
    private static java.util.List<Record> semantic(Connection db, String username,
                                                   double[] queryVector) throws Exception {
        //  OPERATOR(public.<=>): tenant search_paths do not include public, so the
        //  pgvector cosine-distance operator must be schema-qualified explicitly.
        return db.fetchAll(
                "select id, scope, mem_key, mem_value from llm_memory "
                + "where embedding is not null "
                + "and (scope = 'tenant' or (scope = 'user' and username = ?)) "
                + "order by embedding operator(public.<=>) ?::public.vector "
                + "limit " + SEMANTIC_LIMIT,
                username, VectorIndexService.toVectorLiteral(queryVector));
    }

    /** Rows of one scope whose key or value contains any keyword, newest first. */
    private static java.util.List<Record> relevant(Connection db, String scope, String username,
                                                   java.util.List<String> keywords) throws Exception {
        StringBuilder matches = new StringBuilder();
        java.util.List<Object> args = new java.util.ArrayList<>();
        args.add(scope);
        if (username != null)
            args.add(username);
        for (String kw : keywords) {
            if (matches.length() > 0)
                matches.append(" or ");
            matches.append("lower(mem_key) like ? or lower(mem_value) like ?");
            args.add("%" + kw + "%");
            args.add("%" + kw + "%");
        }
        String sql = "select id, scope, mem_key, mem_value from llm_memory where scope = ? "
                + (username != null ? "and username = ? " : "and username is null ")
                + "and (" + matches + ") order by updated_at desc limit " + RELEVANT_LIMIT;
        return db.fetchAll(sql, args.toArray());
    }

    /** The newest rows of one scope (the ambient personalization tail). */
    private static java.util.List<Record> newest(Connection db, String scope,
                                                 String username) throws Exception {
        String sql = "select id, scope, mem_key, mem_value from llm_memory where scope = ? "
                + (username != null ? "and username = ? " : "and username is null ")
                + "order by updated_at desc limit " + AMBIENT_LIMIT;
        return username != null ? db.fetchAll(sql, scope, username) : db.fetchAll(sql, scope);
    }

    /**
     * Rows found by vector similarity are marked <code>retrieval: "vector"</code>
     * (the same marker semantic document hits carry) so answer composition can
     * distinguish a similarity hit from an exact keyword match.
     */
    private static void collect(java.util.LinkedHashMap<Long, JSONObject> selected,
                                java.util.List<Record> rows, boolean vector) throws Exception {
        for (Record row : rows) {
            long id = row.getLong("id");
            if (selected.containsKey(id))
                continue;
            String value = row.getString("mem_value");
            if (value != null  &&  value.length() > VALUE_CHARS)
                value = value.substring(0, VALUE_CHARS) + "...";
            JSONObject m = new JSONObject();
            m.put("id", id);
            m.put("scope", row.getString("scope"));
            m.put("key", row.getString("mem_key"));
            m.put("value", value);
            if (vector)
                m.put("retrieval", "vector");
            selected.put(id, m);
        }
    }

    /**
     * Every memory the acting user may see — their own user-scoped rows plus all
     * tenant-scoped rows, full (untruncated) values, for the Memories screen.
     * User rows first, then tenant rows, newest first within each.
     */
    public static JSONArray list(Connection db, Actor actor) throws Exception {
        return db.fetchAllJSON(
                "select id, scope, mem_key, mem_value, created_by, updated_at from llm_memory "
                + "where (scope = 'user' and username = ?) or scope = 'tenant' "
                + "order by scope desc, updated_at desc", actor.getUsername());
    }

    /**
     * Delete one memory: a user may always forget their own user-scoped rows;
     * forgetting a tenant-scoped row requires the write permission (denials are
     * audited by the permission check).  Another user's rows can never be touched.
     */
    public static void forget(Connection db, Actor actor, long id) throws Exception {
        Record row = db.fetchOne("select * from llm_memory where id = ?", id);
        if (row == null)
            throw new Exception("Memory " + id + " does not exist");
        if ("user".equals(row.getString("scope"))) {
            if (!actor.getUsername().equals(row.getString("username")))
                throw new Exception("You can only forget your own memories");
        } else
            actor.require(db, Permissions.WRITE);
        db.execute("delete from llm_memory where id = ?", id);
    }

    /**
     * Deterministic parse of a memory statement — "My name is Blake.",
     * "Remember that our fiscal year is February to January" — into
     * <code>{scope: user|tenant, key, value}</code>, or null when the message does not
     * have that shape.  "my" scopes to the user, "our" to the tenant.  Used by the
     * mock classifier and as the orchestrator's fallback when a real classifier
     * returns intent <code>remember</code> without key/value (rule 8: usable with no
     * LLM at all).
     */
    public static JSONObject parseStatement(String message) {
        if (message == null)
            return null;
        Matcher m = STATEMENT.matcher(message.trim());
        if (!m.find())
            return null;
        String key = normalizeKey(m.group(2));
        String value = m.group(3).trim();
        if (key.isEmpty()  ||  value.isEmpty())
            return null;
        JSONObject out = new JSONObject();
        out.put("scope", "my".equalsIgnoreCase(m.group(1)) ? "user" : "tenant");
        out.put("key", key);
        out.put("value", value);
        return out;
    }

    /** Lowercase snake_case, so "Favorite Color" and "favorite color" are one key. */
    public static String normalizeKey(String key) {
        if (key == null)
            return "";
        return key.trim().toLowerCase().replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
    }
}
