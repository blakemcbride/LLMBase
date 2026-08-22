package com.llmbase.tenant;

import org.kissweb.database.Connection;
import org.kissweb.restServer.RequestConnectionPreparer;
import org.kissweb.restServer.UserData;

/**
 * The LLMBase per-request schema switch (registered in <code>KissInit.groovy</code>).
 * After authentication and before any web service runs, the request's connection is
 * pointed at the authenticated user's tenant schema — so every web service is
 * tenant-neutral.  Fail-closed: an authenticated session without a resolvable, enabled
 * tenant aborts the request; unauthenticated-allowed requests get only the public schema
 * (which holds no business tables).
 */
public class LlmBaseConnectionPreparer implements RequestConnectionPreparer {

    /** UserData key holding the session's tenant id (set at login). */
    public static final String TENANT_ID_KEY = "llmbase.tenantId";

    /** Cached result of the statement-cache safety check (null = ok). */
    private static volatile String statementCacheProblemCached;
    private static volatile boolean statementCacheChecked;

    /**
     * Tenant isolation depends on the connection's <code>search_path</code>, and a
     * POOLED PreparedStatement pins the unqualified table names it was prepared
     * with to the schema that was active AT PREPARE TIME — so C3P0 statement
     * caching would silently serve one tenant's statements against another
     * tenant's request.  This check refuses to run ANY request while statement
     * caching is configured; disabling isolation must be impossible by
     * configuration accident.
     *
     * @param env configuration lookup (application.ini); injectable for tests
     * @return the problem text, or null when the configuration is safe
     */
    public static String statementCacheProblem(java.util.function.Function<String, String> env) {
        for (String key : new String[]{"DatabaseMaxStatements", "DatabaseMaxStatementsPerConnection"}) {
            String value = env.apply(key);
            if (value == null  ||  value.trim().isEmpty())
                continue;
            try {
                if (Integer.parseInt(value.trim()) > 0)
                    return key + " = " + value.trim() + " in application.ini enables prepared-"
                            + "statement caching, which BREAKS schema-per-tenant isolation "
                            + "(cached statements stay bound to the schema they were prepared "
                            + "in).  Remove the setting.";
            } catch (NumberFormatException ignored) {
                //  Unparseable values do not enable the cache.
            }
        }
        return null;
    }

    private static void requireSafeStatementCacheConfig() throws Exception {
        if (!statementCacheChecked) {
            statementCacheProblemCached = statementCacheProblem(key -> {
                Object v = org.kissweb.restServer.MainServlet.getEnvironment(key);
                return v == null ? null : v.toString();
            });
            statementCacheChecked = true;
        }
        if (statementCacheProblemCached != null)
            throw new Exception(statementCacheProblemCached);
    }

    @Override
    public void prepare(Connection db, UserData userData) throws Exception {
        requireSafeStatementCacheConfig();
        TenantRegistry.clearCurrent();
        if (userData == null) {
            //  Allowed-without-authentication call with no session: public schema only.
            TenantSchema.use(db, "public");
            return;
        }
        String tenantId = (String) userData.getUserData(TENANT_ID_KEY);
        if (tenantId == null)
            throw new Exception("No tenant is associated with this session");
        TenantInfo ti = TenantRegistry.getById(tenantId);
        if (ti == null)
            throw new Exception("Unknown tenant for this session");
        if (!ti.isEnabled())
            throw new Exception("Tenant is disabled");
        TenantSchema.use(db, ti.getTenantId());
        TenantRegistry.setCurrent(ti);
        //  Warm the tenant's LLM client from its llm_settings row (one-time per tenant;
        //  a missing/invalid configuration is cached as such and surfaces only on LLM use).
        com.llmbase.llm.LlmClients.ensureLoaded(db, ti);
    }

    @Override
    public void release(Connection db) {
        TenantRegistry.clearCurrent();
        TenantSchema.reset(db);
    }
}
