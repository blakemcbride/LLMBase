package com.llmbase.retrieval;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.database.Connection;

import com.llmbase.Config;
import com.llmbase.llm.Embeddings;
import com.llmbase.llm.TenantLlmSettings;

/**
 * Shared vector (embedding) support for semantic retrieval.  Embeddings live in
 * PostgreSQL — pgvector columns inside each tenant's schema (today: the
 * <code>embedding</code> column on <code>llm_memory</code>) — so they sit with the rest
 * of the tenant's data: structurally isolated, and they travel with a schema
 * backup/restore.  No external vector server.
 * <br><br>
 * Text is embedded with the tenant's configured embeddings provider
 * ({@link Embeddings}); vector features are active only when the installation-wide
 * <code>LlmBaseVectorEnabled</code> is on AND the tenant has a valid embeddings
 * configuration.  Everything degrades gracefully: a failure is logged and keyword
 * retrieval carries on (non-negotiable rule 8).
 */
public final class VectorIndexService {

    private static final Logger logger = LogManager.getLogger("llmbase.vector");

    private VectorIndexService() {}

    /**
     * Whether vector features are active for the current tenant:
     * <code>LlmBaseVectorEnabled</code> is on and the tenant has a valid embeddings
     * provider configured.
     */
    public static boolean isAvailable(Connection db) {
        if (!Config.get().isVectorEnabled())
            return false;
        try {
            TenantLlmSettings s = TenantLlmSettings.load(db);
            return s != null  &&  !s.getEmbeddingProvider().isEmpty()
                    &&  s.validateEmbeddings().isEmpty();
        } catch (Exception e) {
            logger.error("Reading embeddings settings failed", e);
            return false;
        }
    }

    /**
     * Embed one query with the tenant's provider, or null when vector features are
     * off or the provider fails (callers degrade to keyword retrieval).  Retrieval
     * computes this ONCE per request and shares the vector across every semantic
     * search that request performs.
     */
    public static double[] embedQuery(Connection db, String query) {
        try {
            if (!isAvailable(db))
                return null;
            return Embeddings.embed(TenantLlmSettings.load(db), query);
        } catch (Exception e) {
            logger.error("Query embedding failed; keyword retrieval carries on", e);
            return null;
        }
    }

    /** pgvector input form: [v1,v2,...] */
    public static String toVectorLiteral(double[] vector) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0)
                sb.append(',');
            sb.append(vector[i]);
        }
        return sb.append(']').toString();
    }
}
