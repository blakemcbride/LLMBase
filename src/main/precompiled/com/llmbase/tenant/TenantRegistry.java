package com.llmbase.tenant;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;

/**
 * In-memory map of the tenants in <code>admin.tenant</code>.  Loaded at startup
 * and refreshable while the system is
 * running; also holds the current request's tenant in a thread-local, set by the
 * connection preparer and cleared on connection release.
 */
public final class TenantRegistry {

    private static final ConcurrentHashMap<String, TenantInfo> byShortName = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, TenantInfo> byId = new ConcurrentHashMap<>();
    private static final ThreadLocal<TenantInfo> current = new ThreadLocal<>();

    private TenantRegistry() {}

    /**
     * (Re)load the tenant map from <code>admin.tenant</code>.  Thread-safe; can be called on a
     * running system after a tenant is added or changed.
     */
    public static synchronized void load(Connection db) throws Exception {
        List<Record> recs = db.fetchAll("select tenant_id, organization_id, name, short_name, enabled, external_file_root from admin.tenant");
        ConcurrentHashMap<String, TenantInfo> newByShort = new ConcurrentHashMap<>();
        ConcurrentHashMap<String, TenantInfo> newById = new ConcurrentHashMap<>();
        for (Record rec : recs) {
            TenantInfo ti = new TenantInfo(
                    rec.getString("tenant_id").trim(),
                    rec.getString("organization_id").trim(),
                    rec.getString("name"),
                    rec.getString("short_name"),
                    "Y".equals(rec.getString("enabled")),
                    rec.getString("external_file_root"));
            newByShort.put(ti.getShortName(), ti);
            newById.put(ti.getTenantId(), ti);
        }
        byShortName.clear();
        byShortName.putAll(newByShort);
        byId.clear();
        byId.putAll(newById);
    }

    /** The tenant with the given login short name, or null. */
    public static TenantInfo getByShortName(String shortName) {
        if (shortName == null)
            return null;
        return byShortName.get(shortName.trim().toLowerCase());
    }

    /** The tenant with the given tenant id (schema name), or null. */
    public static TenantInfo getById(String tenantId) {
        if (tenantId == null)
            return null;
        return byId.get(tenantId.trim());
    }

    /** All known tenants. */
    public static List<TenantInfo> all() {
        return new ArrayList<>(byId.values());
    }

    /** Set the current request's tenant (called by the connection preparer). */
    public static void setCurrent(TenantInfo ti) {
        current.set(ti);
    }

    /** The current request's tenant, or null when none is established. */
    public static TenantInfo getCurrent() {
        return current.get();
    }

    /** Clear the current request's tenant. */
    public static void clearCurrent() {
        current.remove();
    }
}
