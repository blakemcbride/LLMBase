package com.llmbase.obs;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

/**
 * In-memory observability counters.  Thread-safe, cheap, and
 * JVM-wide (they aggregate across tenants — durable per-tenant records already exist:
 * llm_tool_call, llm_approval, llm_audit, ad-hoc run rows).  Reset on restart by
 * design; the Observability endpoint snapshots them for inspection.
 */
public final class Metrics {

    private Metrics() {}

    // ------------------------------------------------------------------ LLM calls

    private static final class LlmStat {
        final AtomicLong calls = new AtomicLong();
        final AtomicLong errors = new AtomicLong();
        final AtomicLong totalMs = new AtomicLong();
        volatile String lastError;
    }

    private static final Map<String, LlmStat> llm = new ConcurrentHashMap<>();

    /**
     * Record one LLM operation (every provider, mock included).
     */
    public static void recordLlm(String operation, String provider, long ms, boolean ok, String error) {
        LlmStat s = llm.computeIfAbsent(operation + "|" + provider, k -> new LlmStat());
        s.calls.incrementAndGet();
        s.totalMs.addAndGet(ms);
        if (!ok) {
            s.errors.incrementAndGet();
            s.lastError = error;
        }
    }

    // ------------------------------------------------------------------ retrieval

    private static final AtomicLong retrievals = new AtomicLong();
    private static final AtomicLong retrievalMemories = new AtomicLong();

    /**
     * Record one context assembly and what it found.
     */
    public static void recordRetrieval(int memories) {
        retrievals.incrementAndGet();
        retrievalMemories.addAndGet(memories);
    }

    // ------------------------------------------------------------------ tool calls

    private static final class ToolStat {
        final AtomicLong ok = new AtomicLong();
        final AtomicLong error = new AtomicLong();
        final AtomicLong denied = new AtomicLong();
    }

    private static final Map<String, ToolStat> tools = new ConcurrentHashMap<>();

    /**
     * Record one tool invocation outcome (status: ok | error | denied).
     */
    public static void recordTool(String toolName, String status) {
        ToolStat s = tools.computeIfAbsent(toolName, k -> new ToolStat());
        if ("ok".equals(status))
            s.ok.incrementAndGet();
        else if ("denied".equals(status))
            s.denied.incrementAndGet();
        else
            s.error.incrementAndGet();
    }

    // ------------------------------------------------------------------ snapshot

    /**
     * The full counter snapshot:
     * <code>{llm: [...], retrieval: {...}, tools: [...]}</code>.
     */
    public static JSONObject snapshot() {
        JSONObject out = new JSONObject();

        JSONArray llmArr = new JSONArray();
        llm.forEach((key, s) -> {
            int sep = key.indexOf('|');
            JSONObject j = new JSONObject();
            j.put("operation", key.substring(0, sep));
            j.put("provider", key.substring(sep + 1));
            long calls = s.calls.get();
            j.put("calls", calls);
            j.put("errors", s.errors.get());
            j.put("avgMs", calls == 0 ? 0 : s.totalMs.get() / calls);
            if (s.lastError != null)
                j.put("lastError", s.lastError);
            llmArr.put(j);
        });
        out.put("llm", llmArr);

        JSONObject r = new JSONObject();
        r.put("searches", retrievals.get());
        r.put("memoryHits", retrievalMemories.get());
        out.put("retrieval", r);

        JSONArray toolArr = new JSONArray();
        tools.forEach((name, s) -> {
            JSONObject j = new JSONObject();
            j.put("tool", name);
            j.put("ok", s.ok.get());
            j.put("error", s.error.get());
            j.put("denied", s.denied.get());
            toolArr.put(j);
        });
        out.put("tools", toolArr);
        return out;
    }

    /**
     * Zero every counter (tests).
     */
    public static void reset() {
        llm.clear();
        tools.clear();
        retrievals.set(0);
        retrievalMemories.set(0);
    }
}
