package com.llmbase.security;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;

import com.llmbase.TestDb;
import com.llmbase.memory.MemoryService;
import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantProvisioner;
import com.llmbase.tenant.TenantSchema;

import static org.junit.jupiter.api.Assertions.*;

class SecurityTest {

    private static Connection db;

    private static Actor admin() {
        return new Actor("sectester", Set.of(Permissions.READ, Permissions.WRITE, Permissions.ADMIN,
                Permissions.TOOL_EXECUTE, Permissions.USER_ADMIN));
    }

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
        TestDb.useTenant(db, TestDb.tenant1());
    }

    @AfterAll
    static void teardown() throws Exception {
        if (db != null) {
            db.commit();
            db.close();
        }
    }

    @Test
    void rolesAreSeededPerTenant() throws Exception {
        List<Record> roles = PermissionService.listRoles(db);
        assertEquals(3, roles.size());   // tenant_admin, staff, readonly
    }

    @Test
    void effectivePermissionsComeFromRoles() throws Exception {
        int userId = UserAdminService.createUser(db, "staffer1", "pw12345", true, List.of("staff"), admin());
        db.commit();
        Set<String> perms = PermissionService.loadEffectivePermissions(db, userId);
        assertTrue(perms.contains(Permissions.WRITE));
        assertTrue(perms.contains(Permissions.TOOL_EXECUTE));
        assertFalse(perms.contains(Permissions.USER_ADMIN));
        assertFalse(perms.contains(Permissions.ADMIN));

        //  Role change is reflected on reload.
        UserAdminService.updateUser(db, userId, true, null, List.of("readonly"), admin());
        db.commit();
        perms = PermissionService.loadEffectivePermissions(db, userId);
        assertEquals(Set.of(Permissions.READ), perms);
    }

    @Test
    void mutationWithoutPermissionFailsAndIsAudited() throws Exception {
        //  Forgetting a tenant-scoped memory requires the write permission; the
        //  denial is audited and the row survives.
        long tenantMemory = MemoryService.remember(db, admin(), "tenant", "sec_probe", "guarded");
        db.commit();
        Actor nobody = new Actor("nobody", Set.of(Permissions.READ));
        assertThrows(PermissionException.class,
                () -> MemoryService.forget(db, nobody, tenantMemory));
        db.rollback();
        assertTrue(db.exists("select 1 from llm_audit where actor = 'nobody' and action = ? and result_status = 'denied'",
                Permissions.WRITE));
        assertTrue(db.exists("select 1 from llm_memory where id = ?", tenantMemory));
        MemoryService.forget(db, admin(), tenantMemory);
        db.commit();
    }

    @Test
    void mutationWithPermissionSucceedsAndIsAudited() throws Exception {
        int userId = UserAdminService.createUser(db, "audited1", "pw12345", true, List.of("readonly"), admin());
        db.commit();
        assertTrue(db.exists("select 1 from llm_audit where action = 'user.create' and result_status = 'ok' and target_id = ?",
                String.valueOf(userId)));
    }

    @Test
    void provisioningCreatesFirstTenantAdmin() throws Exception {
        TenantInfo ti = TenantProvisioner.createTenant(db, "sec1", "Security Tenant", true, "boss", "bosspw123");
        TenantSchema.use(db, ti.getTenantId());
        Record user = db.fetchOne("select user_id from users where user_name = 'boss'");
        assertNotNull(user);
        Set<String> perms = PermissionService.loadEffectivePermissions(db, user.getInt("user_id"));
        assertTrue(perms.contains(Permissions.USER_ADMIN));
        assertTrue(perms.contains(Permissions.ADMIN));
        db.commit();
        TestDb.useTenant(db, TestDb.tenant1());
    }

    @Test
    void grantToRoleIsIdempotent() throws Exception {
        String testPerm = "llmbase.test.only";
        PermissionService.grantToRole(db, "tenant_admin", testPerm);
        PermissionService.grantToRole(db, "tenant_admin", testPerm);
        db.commit();
        Record rec = db.fetchOne("select count(*) n from llm_role_permission rp join llm_role r on r.id = rp.role_id " +
                "where r.name = 'tenant_admin' and rp.permission = ?", testPerm);
        assertEquals(1L, (long) rec.getLong("n"));
    }
}
