package com.llmbase.tenant;

/**
 * One tenant, as cached by {@link TenantRegistry} from <code>admin.tenant</code>.
 * Immutable.
 */
public final class TenantInfo {

    private final String tenantId;          // = the tenant's schema name
    private final String organizationId;
    private final String name;
    private final String shortName;         // what the user logs in with
    private final boolean enabled;
    private final String externalFileRoot;  // per-tenant document storage root

    public TenantInfo(String tenantId, String organizationId, String name, String shortName,
                      boolean enabled, String externalFileRoot) {
        this.tenantId = tenantId;
        this.organizationId = organizationId;
        this.name = name;
        this.shortName = shortName;
        this.enabled = enabled;
        this.externalFileRoot = externalFileRoot;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getOrganizationId() {
        return organizationId;
    }

    public String getName() {
        return name;
    }

    public String getShortName() {
        return shortName;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getExternalFileRoot() {
        return externalFileRoot;
    }
}
