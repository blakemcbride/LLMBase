package com.llmbase.security;

/**
 * Kernel permission constants.  Permissions are granted to roles
 * (<code>llm_role_permission</code>); roles are granted to users (<code>llm_user_role</code>);
 * both live inside each tenant schema, so authorization is per-tenant structurally.
 * Later phases add builder and per-entity permissions (LLMBase-Spec.md).
 */
public final class Permissions {

    private Permissions() {}

    public static final String READ         = "llmbase.read";
    public static final String WRITE        = "llmbase.write";
    public static final String ADMIN        = "llmbase.admin";
    public static final String TOOL_EXECUTE = "llmbase.tool.execute";
    public static final String USER_ADMIN   = "llmbase.user.admin";

    //  Note: tenant administration is NOT a permission.  It is gated by membership in the
    //  special 'admin' tenant (see TenantAdmin / TenantProvisioner.ADMIN_SHORT_NAME), so any
    //  user of the admin tenant may administer tenants and no other tenant's users can.
}
