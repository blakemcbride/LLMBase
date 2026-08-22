package com.llmbase.db;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import groovy.lang.GroovyClassLoader;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.database.SchemaGraph;
import org.kissweb.restServer.MainServlet;

import com.llmbase.tenant.TenantSchema;

/**
 * The LLMBase schema migration system.
 * <br><br>
 * The schema version is a <b>sequential integer, tracked per schema</b>.  Each version
 * corresponds to exactly one update script — SQL or Groovy — in one of two streams:
 * <ul>
 *   <li><code>schema/admin/V&lt;n&gt;__desc.(sql|groovy)</code> — the control-plane stream, applied
 *       to the <code>admin</code> schema;</li>
 *   <li><code>schema/tenant/V&lt;n&gt;__desc.(sql|groovy)</code> — the tenant-template stream, applied
 *       to <code>master</code> and to <b>every tenant schema independently</b>.</li>
 * </ul>
 * Scripts are tenant-neutral: they run with <code>search_path</code> set to the target schema and
 * must not name any schema.  A Groovy script is a class with a
 * <code>static void migrate(org.kissweb.database.Connection db)</code> method, invoked with the
 * connection already switched to the target schema.
 * <br><br>
 * At every startup {@link #migrate(Connection)} checks each schema and runs, in order,
 * exactly the scripts above that schema's current version — so tenants restored from
 * backup or moved in from another server, each at a different version, are all rolled
 * forward to current.  The version log (<code>llm_schema_version</code>) lives <b>inside each
 * schema</b>, so it travels with a moved tenant.  Each script runs in a transaction with its
 * version row; a failure rolls back cleanly, leaving that schema at its prior version,
 * and aborts with an error naming the schema and script.
 * <br><br>
 * Version numbers must be contiguous starting at 1; gaps and duplicates are rejected.
 * A stream directory that is missing or contains no scripts also aborts the migration
 * (before anything is created) with an error naming the directory — otherwise a
 * misresolved script root would silently leave a fresh database half-created: bare
 * schemas holding nothing but empty <code>llm_schema_version</code> tables.
 */
public final class SchemaMigrator {

    private static final Logger logger = LogManager.getLogger(SchemaMigrator.class);

    private static final Pattern SCRIPT_PATTERN = Pattern.compile("V(\\d+)__(.+)\\.(sql|groovy)");

    private static String scriptRoot;  // directory containing the admin/ and tenant/ streams

    private SchemaMigrator() {}

    /**
     * Set the directory containing the <code>admin/</code> and <code>tenant/</code> script streams.
     * Production sets this from <code>KissInit.groovy</code>; tests set it explicitly.
     * When unset, defaults to <code>&lt;application path&gt;/scripts/llmbase/schema</code>.
     */
    public static void setScriptRoot(String path) {
        scriptRoot = path;
    }

    private static File resolveRoot() {
        String root = scriptRoot;
        if (root == null  ||  root.isEmpty())
            root = MainServlet.getApplicationPath() + "scripts/llmbase/schema";
        return new File(root);
    }

    /**
     * Bring every schema up to the current version: <code>admin</code> (admin stream), then
     * <code>master</code> and every tenant schema listed in <code>admin.tenant</code> (tenant stream).
     * Invoked from <code>KissInit.init2()</code> at every startup.
     */
    public static void migrate(Connection db) throws Exception {
        File root = resolveRoot();
        List<Script> adminScripts = loadStream(new File(root, "admin"));
        List<Script> tenantScripts = loadStream(new File(root, "tenant"));

        rawExecute(db, "create schema if not exists admin");
        db.commit();
        applyStream(db, "admin", adminScripts);

        rawExecute(db, "create schema if not exists master");
        db.commit();
        applyStream(db, "master", tenantScripts);

        for (String tenantId : tenantSchemas(db))
            applyStream(db, tenantId, tenantScripts);

        TenantSchema.reset(db);
        //  Schema shapes may have changed; drop any cached schema graphs.
        SchemaGraph.clearSchemaCache();
    }

    /**
     * Apply the tenant-template stream to one schema (used when provisioning a new
     * tenant, and by tests).  The schema must already exist.
     */
    public static void applyTenantStream(Connection db, String schemaName) throws Exception {
        applyStream(db, schemaName, loadStream(new File(resolveRoot(), "tenant")));
    }

    /**
     * Apply the tenant-template stream to one schema, up to and including
     * <code>maxVersion</code> only (test support: simulate a tenant at an older version).
     */
    public static void applyTenantStream(Connection db, String schemaName, int maxVersion) throws Exception {
        List<Script> limited = new ArrayList<>();
        for (Script s : loadStream(new File(resolveRoot(), "tenant")))
            if (s.version <= maxVersion)
                limited.add(s);
        applyStream(db, schemaName, limited);
    }

    /**
     * Current version of every managed schema: admin, master, and each tenant schema.
     */
    public static Map<String, Integer> versions(Connection db) throws Exception {
        Map<String, Integer> result = new HashMap<>();
        result.put("admin", currentVersion(db, "admin"));
        result.put("master", currentVersion(db, "master"));
        for (String tenantId : tenantSchemas(db))
            result.put(tenantId, currentVersion(db, tenantId));
        return result;
    }

    private static List<String> tenantSchemas(Connection db) throws Exception {
        List<String> ids = new ArrayList<>();
        for (Record rec : db.fetchAll("select tenant_id from admin.tenant"))
            ids.add(rec.getString("tenant_id").trim());
        return ids;
    }

    private static void applyStream(Connection db, String schemaName, List<Script> scripts) throws Exception {
        setSearchPath(db, schemaName);
        ensureVersionTable(db);
        int current = fetchCurrentVersion(db);
        for (Script script : scripts) {
            if (script.version <= current)
                continue;
            try {
                if (script.groovy)
                    runGroovy(db, script.file);
                else
                    rawExecute(db, new String(Files.readAllBytes(script.file.toPath()), StandardCharsets.UTF_8));
                db.execute("insert into llm_schema_version (version, description) values (?, ?)",
                        script.version, script.description);
                db.commit();
                logger.info("Schema " + schemaName + " migrated to version " + script.version
                        + " (" + script.file.getName() + ")");
            } catch (Exception e) {
                try {
                    db.rollback();
                } catch (Exception ignored) {
                }
                throw new Exception("Migration failed for schema " + schemaName + " at version "
                        + script.version + " (" + script.file.getName() + "): " + e.getMessage(), e);
            }
        }
    }

    private static int currentVersion(Connection db, String schemaName) throws Exception {
        setSearchPath(db, schemaName);
        ensureVersionTable(db);
        return fetchCurrentVersion(db);
    }

    private static void ensureVersionTable(Connection db) throws Exception {
        rawExecute(db, "create table if not exists llm_schema_version (" +
                "version integer primary key, " +
                "description varchar(200) not null, " +
                "applied_at timestamp with time zone not null default current_timestamp)");
        db.commit();
    }

    private static int fetchCurrentVersion(Connection db) throws Exception {
        Record rec = db.fetchOne("select max(version) mv from llm_schema_version");
        if (rec == null)
            return 0;
        Integer mv = rec.getInt("mv");
        return mv == null ? 0 : mv;
    }

    private static void runGroovy(Connection db, File file) throws Exception {
        try (GroovyClassLoader gcl = new GroovyClassLoader(SchemaMigrator.class.getClassLoader())) {
            Class<?> cls = gcl.parseClass(file);
            Method m = cls.getMethod("migrate", Connection.class);
            m.invoke(null, db);
        }
    }

    /**
     * Load and validate one script stream: names must match V&lt;n&gt;__desc.(sql|groovy),
     * versions must be contiguous starting at 1, no duplicates.  A stream directory
     * that is missing or holds no scripts is a fatal configuration error, never an
     * empty stream — silently proceeding would half-create a fresh database.
     */
    static List<Script> loadStream(File dir) throws Exception {
        if (!dir.isDirectory())
            throw new Exception("Schema script stream directory not found: " + dir.getAbsolutePath()
                    + " (script root misconfigured or scripts not deployed); refusing to migrate");
        List<Script> scripts = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files != null)
            for (File f : files) {
                if (!f.isFile())
                    continue;
                Matcher m = SCRIPT_PATTERN.matcher(f.getName());
                if (!m.matches())
                    throw new Exception("Schema script has an invalid name (expected V<n>__desc.sql|groovy): " + f.getPath());
                scripts.add(new Script(Integer.parseInt(m.group(1)), m.group(2), f, "groovy".equals(m.group(3))));
            }
        if (scripts.isEmpty())
            throw new Exception("No schema scripts found in " + dir.getAbsolutePath()
                    + " (script root misconfigured or scripts not deployed); refusing to migrate");
        scripts.sort((a, b) -> Integer.compare(a.version, b.version));
        int expected = 1;
        for (Script s : scripts) {
            if (s.version < expected)
                throw new Exception("Duplicate schema script version " + s.version + " in " + dir.getPath());
            if (s.version > expected)
                throw new Exception("Gap in schema script versions in " + dir.getPath()
                        + ": expected V" + expected + ", found V" + s.version);
            expected++;
        }
        return scripts;
    }

    private static void setSearchPath(Connection db, String schemaName) throws SQLException {
        rawExecute(db, "set search_path to " + TenantSchema.validated(schemaName));
    }

    private static void rawExecute(Connection db, String sql) throws SQLException {
        //  A plain Statement (simple query protocol) so multi-statement SQL scripts and
        //  dollar-quoted function bodies execute as-is.
        try (Statement st = db.getSQLConnection().createStatement()) {
            st.execute(sql);
        }
    }

    static final class Script {
        final int version;
        final String description;
        final File file;
        final boolean groovy;

        Script(int version, String description, File file, boolean groovy) {
            this.version = version;
            this.description = description;
            this.file = file;
            this.groovy = groovy;
        }
    }
}
