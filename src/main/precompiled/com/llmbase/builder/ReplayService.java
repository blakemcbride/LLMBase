package com.llmbase.builder;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;
import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantProvisioner;
import com.llmbase.tenant.TenantRegistry;
import com.llmbase.tenant.TenantSchema;

/**
 * Build-script export and replay (LLMBase-Spec.md §6.7, D-M2).  A build script
 * is the ordered build log — every applied instruction in both forms (the
 * user's English and the normalized compiled ops).  Two replay modes:
 * <ul>
 *   <li><b>exact</b> — re-execute the OPS in order, no LLM involved: the
 *       replayed catalog is identical to the source's, guaranteed;</li>
 *   <li><b>reinterpret</b> — re-compile the ENGLISH through the LLM, one
 *       instruction at a time: a fresh derivation that may legitimately
 *       differ (names, types) while meaning the same thing.</li>
 * </ul>
 */
public final class ReplayService {

    private static final Logger logger = LogManager.getLogger(ReplayService.class);

    public static final int FORMAT_VERSION = 1;

    private ReplayService() {}

    /**
     * The current tenant's build log as a portable build script:
     * <code>{formatVersion, exportedAt, instructions: [{seq, instruction, ops}]}</code>.
     */
    public static JSONObject exportScript(Connection db, Actor actor) throws Exception {
        actor.require(db, Permissions.ADMIN);
        JSONObject script = new JSONObject();
        script.put("formatVersion", FORMAT_VERSION);
        script.put("exportedAt", java.time.Instant.now().toString());
        JSONArray instructions = new JSONArray();
        for (Record row : db.fetchAll("select * from app_build_log order by seq")) {
            JSONObject instruction = new JSONObject();
            instruction.put("seq", row.getInt("seq"));
            instruction.put("instruction", row.getString("instruction_text"));
            instruction.put("ops", new JSONArray(row.getString("ops_json")));
            instructions.put(instruction);
        }
        script.put("instructions", instructions);
        return script;
    }

    /**
     * EXACT replay: apply a build script's ops, in order, to the current
     * tenant — which must not have been built in yet (an empty build log).
     * Each instruction is committed as it applies (stop-on-error leaves the
     * earlier instructions in place; a fresh-tenant provisioning wrapper —
     * M7 — discards the whole schema on failure).  Returns the number of
     * instructions applied.
     */
    public static int applyScript(Connection db, Actor actor, JSONObject script) throws Exception {
        actor.require(db, Permissions.ADMIN);
        if (script.getInt("formatVersion", -1) != FORMAT_VERSION)
            throw new BuildException("unsupported build-script formatVersion (expected "
                    + FORMAT_VERSION + ")");
        Record existing = db.fetchOne("select coalesce(max(seq), 0) n from app_build_log");
        if (existing.getInt("n") != 0)
            throw new BuildException("exact replay requires a fresh application (this tenant's "
                    + "build log is not empty)");
        JSONArray instructions = script.getJSONArray("instructions", true);
        int applied = 0;
        for (int i = 0; i < instructions.length(); i++) {
            JSONObject instruction = instructions.getJSONObject(i);
            BuildEngine.applyInstruction(db, actor,
                    instruction.getString("instruction", ""),
                    instruction.getJSONArray("ops"));
            db.commit();
            applied++;
        }
        return applied;
    }

    /**
     * REINTERPRET replay: re-compile each instruction's ENGLISH through the
     * LLM (the calling administrator's tenant provides the client) and apply
     * the fresh plans in order — stop-on-error.  The target tenant must not
     * have been built in yet.  Returns the number of instructions applied.
     */
    public static int reinterpretScript(Connection db, Actor actor, JSONObject script)
            throws Exception {
        actor.require(db, Permissions.ADMIN);
        if (script.getInt("formatVersion", -1) != FORMAT_VERSION)
            throw new BuildException("unsupported build-script formatVersion (expected "
                    + FORMAT_VERSION + ")");
        Record existing = db.fetchOne("select coalesce(max(seq), 0) n from app_build_log");
        if (existing.getInt("n") != 0)
            throw new BuildException("replay requires a fresh application (this tenant's "
                    + "build log is not empty)");
        JSONArray instructions = script.getJSONArray("instructions", true);
        int applied = 0;
        for (int i = 0; i < instructions.length(); i++) {
            String english = instructions.getJSONObject(i).getString("instruction", "");
            try {
                JSONObject plan = BuilderService.propose(db, actor, english);
                BuildEngine.applyInstruction(db, actor, english, plan.getJSONArray("ops"));
                db.commit();
            } catch (BuildException e) {
                throw new BuildException("instruction " + (i + 1) + " (\"" + english
                        + "\") failed on reinterpretation: " + e.getMessage());
            }
            applied++;
        }
        return applied;
    }

    /**
     * Import a build script in the requested mode ("exact" — the default —
     * or "reinterpret") into the CURRENT tenant, which must not have built
     * anything yet.  This is how one tenant's FUNCTIONALITY moves to another:
     * the script holds the application definition (and the build
     * conversation), never any records — the receiving tenant gets the whole
     * application, empty.
     */
    public static int importScript(Connection db, Actor actor, JSONObject script, String mode)
            throws Exception {
        return "reinterpret".equals(mode)
                ? reinterpretScript(db, actor, script)
                : applyScript(db, actor, script);
    }

    /**
     * Provision a NEW tenant from a build script: create it (with its first
     * tenant-admin user), replay the script into it (mode "exact" — the
     * default — or "reinterpret"), and on ANY failure remove the tenant
     * entirely — schema, registry rows, everything — so a failed provisioning
     * never leaves a half-built tenant behind.  The caller must be gated
     * (admin-tenant membership) before calling.
     */
    public static TenantInfo provisionTenant(Connection db, Actor actor, String shortName,
                                             String name, String firstUser, String firstPassword,
                                             JSONObject script, String mode) throws Exception {
        TenantInfo ti = TenantProvisioner.createTenant(db, shortName, name, true,
                firstUser, firstPassword);
        db.commit();
        try {
            TenantSchema.use(db, ti.getTenantId());
            importScript(db, actor, script, mode);
            TenantSchema.reset(db);
            return ti;
        } catch (Exception e) {
            //  Clean abort: the failed tenant vanishes entirely (the one shared
            //  deletion path — TenantProvisioner.deleteTenant).
            try {
                db.rollback();
                TenantProvisioner.deleteTenant(db, ti.getTenantId());
            } catch (Exception cleanup) {
                logger.error("Cleanup after failed script provisioning of '" + shortName
                        + "' itself failed", cleanup);
            }
            throw e;
        }
    }
}
