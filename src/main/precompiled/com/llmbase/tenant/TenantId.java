package com.llmbase.tenant;

import java.util.UUID;

/**
 * Tenant identifiers.  A tenant id is a "modified UUID": a random UUID with hyphens
 * replaced by underscores and a first character guaranteed alphabetic, so the value is a
 * valid unquoted PostgreSQL identifier.  The tenant id <b>is</b> the tenant's schema name
 * (36 characters, matching <code>admin.tenant.tenant_id char(36)</code>), globally unique so a
 * tenant can be moved to another database server without a name clash.
 */
public final class TenantId {

    private TenantId() {}

    /**
     * Generate a new tenant id / schema name.
     */
    public static String generate() {
        while (true) {
            String id = UUID.randomUUID().toString().replace('-', '_');
            char c = id.charAt(0);
            if (c >= 'a'  &&  c <= 'z')
                return id;
        }
    }

    /**
     * True if the value has the exact shape of a tenant id (and is therefore safe to use
     * as an unquoted schema name).
     */
    public static boolean isValid(String id) {
        return id != null  &&  id.matches("[a-z][0-9a-f_]{35}");
    }
}
