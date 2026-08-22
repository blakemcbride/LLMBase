package com.llmbase.retrieval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.kissweb.json.JSONArray;

import org.kissweb.database.Connection;

import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;

/**
 * Assembles the {@link WorkingContext} for an agent request.  Tenant-safe
 * structurally (all queries run inside the request's tenant schema) and
 * permission-checked at entry.  The kernel's retrieval sources are the caller's
 * remembered information (memories — keyword, semantic, and ambient recall) and the
 * conversation's recent turns; later phases add the application catalog and dynamic
 * record search.
 */
public class RetrievalService {

    private static final Set<String> STOPWORDS = Set.of(
            "the", "and", "for", "with", "this", "that", "what", "who", "when", "where",
            "why", "how", "did", "does", "has", "have", "had", "was", "were", "are",
            "you", "our", "all", "any", "can", "his", "her", "its", "their", "about",
            "show", "list", "give", "get", "make", "week", "month", "year",
            "please", "create", "add", "new", "open");

    /**
     * Build the working context for a user message.
     */
    public static WorkingContext assemble(Connection db, Actor actor, String userMessage)
            throws Exception {
        actor.require(db, Permissions.READ);
        WorkingContext ctx = new WorkingContext();
        ctx.setUserMessage(userMessage);
        ctx.setUsername(actor.getUsername());
        ctx.setPermissions(new JSONArray(actor.getPermissions()));
        //  Static tools plus the BUILT application's catalog-generated app.* tools.
        ctx.setAvailableTools(com.llmbase.tool.ToolRegistry.list(db, actor));
        //  The built application itself (entities/fields/forms) — the classifier
        //  and the data planner ground Use-mode requests in it.
        ctx.setApplication(com.llmbase.catalog.CatalogJson.toJson(
                com.llmbase.catalog.Catalog.get(db)));
        List<String> keywords = keywords(userMessage);
        //  ONE query embedding per request (null when vector features are off),
        //  shared by every semantic search.
        double[] queryVector = VectorIndexService.embedQuery(db, userMessage);
        //  Remembered generic information grounds personal / organizational
        //  questions, loaded by relevance: keyword hits over ALL rows, semantic hits
        //  when embeddings are configured, plus a thin recency tail — bounded
        //  however many memories accumulate.
        ctx.setMemories(com.llmbase.memory.MemoryService.recall(db, actor, keywords, queryVector));

        ContextBudget.apply(ctx);
        com.llmbase.obs.Metrics.recordRetrieval(ctx.getMemories().length());
        return ctx;
    }

    /**
     * Distinct significant words from the message (lowercased, stopwords removed,
     * at most 8 — deterministic).
     */
    public static List<String> keywords(String message) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (message != null)
            for (String w : message.toLowerCase().split("[^a-z0-9]+")) {
                if (w.length() >= 3  &&  !STOPWORDS.contains(w))
                    out.add(w);
                if (out.size() >= 8)
                    break;
            }
        return new ArrayList<>(out);
    }
}
