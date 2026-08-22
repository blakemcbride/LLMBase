package com.llmbase.retrieval;

import org.kissweb.json.JSONArray;

/**
 * Deterministic context-size limiting.  Two stages:
 * <ol>
 *   <li>a per-section cap (each retrieval list is already ordered most-relevant /
 *       newest first, so trimming drops the least valuable tail);</li>
 *   <li>a total character budget on the serialized <em>retrieved</em> sections —
 *       while over budget, one element is removed from the end of the largest
 *       section, so the same input always trims the same way.</li>
 * </ol>
 * The budget deliberately measures only the sections it can trim (memories today;
 * later phases add theirs).  Fixed content — the tool catalog, permissions,
 * the user message — is excluded: counting it would let an untrimmable catalog
 * silently drain every retrieved section to empty.
 */
public final class ContextBudget {

    public static final int MAX_MEMORIES = 20;
    public static final int DEFAULT_CHAR_BUDGET = 12000;

    private ContextBudget() {}

    /**
     * Trim the context in place to the default character budget.
     */
    public static void apply(WorkingContext ctx) {
        apply(ctx, DEFAULT_CHAR_BUDGET);
    }

    /**
     * Trim the context in place to the given character budget.
     */
    public static void apply(WorkingContext ctx, int charBudget) {
        trim(ctx.getMemories(), MAX_MEMORIES);

        //  Memories are ordered most-relevant first (like every section), so
        //  trimming drops the ambient tail before keyword hits.
        JSONArray memories = ctx.getMemories();
        while (memories.length() > 0  &&  memories.toString().length() > charBudget)
            memories.remove(memories.length() - 1);
    }

    private static void trim(JSONArray arr, int max) {
        while (arr.length() > max)
            arr.remove(arr.length() - 1);
    }
}
