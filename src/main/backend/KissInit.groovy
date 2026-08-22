import org.kissweb.database.Connection
import org.kissweb.restServer.MainServlet
import org.kissweb.restServer.UserCache
import org.kissweb.restServer.UserData
import com.llmbase.db.SchemaMigrator
import com.llmbase.tenant.LlmBaseConnectionPreparer
import com.llmbase.tenant.Seeder
import com.llmbase.tenant.TenantProvisioner
import com.llmbase.tenant.TenantRegistry
import java.util.function.Consumer

class KissInit {

    /**
     * Configure the system.
     */
    static void init() {

        MainServlet.readIniFile "application.ini", "main"

        // Example of how to specify a method that is allowed without authentication
    //    MainServlet.allowWithoutAuthentication("services.MyGroovyService", "addNumbers")

        // LLMBase liveness ping (reveals only the application version)
        MainServlet.allowWithoutAuthentication("services.llmbase.Health", "ping")

        // LLMBase multi-tenancy: after each request is authenticated (and before its web
        // service runs) the request's connection is switched to the user's tenant schema,
        // keeping every web service tenant-neutral.
        MainServlet.setRequestConnectionPreparer(new LlmBaseConnectionPreparer())

        // Set up a global logout handler that runs whenever any user logs out
        // This can be used for cleanup tasks like logging, closing resources, etc.
        UserCache.setLogoutHandler({ UserData ud ->
            // Example: Log the logout event
            println "User ${ud.getUsername()} (ID: ${ud.getUserId()}) is logging out"

            // Add any custom cleanup code here
            // Examples:
            // - Close user-specific resources
            // - Update database logout timestamp
            // - Send notifications
            // - Clean up temporary files
        } as Consumer<UserData>)

    }

    /**
     * Code to run once the database is open but before the app is running.
     */
    static void init2(Connection db) {
        // LLMBase: bring every schema (admin, master, each tenant) up to the current
        // version, load the tenant registry, and seed the dev tenants when enabled.
        SchemaMigrator.setScriptRoot(MainServlet.getApplicationPath() + "scripts/llmbase/schema")
        SchemaMigrator.migrate(db)
        TenantRegistry.load(db)
        // The administration tenant ('admin') always exists; its users administer tenants.
        TenantProvisioner.ensureAdminTenant(db)
        // Dev-only convenience tenants (the demo tenant), gated by LlmBaseSeedDevTenants.
        Seeder.ensure(db)
        db.commit()
    }
}
