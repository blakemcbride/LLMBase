package com.llmbase.builder;

import java.sql.Statement;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.catalog.Catalog;
import com.llmbase.security.Actor;
import com.llmbase.security.AuditService;
import com.llmbase.security.Permissions;

/**
 * Applies one build INSTRUCTION — the user's English plus its compiled ops —
 * to the current tenant (LLMBase-Spec.md §6).  The pipeline is deterministic:
 * validate/normalize the whole batch against the catalog, apply each op
 * (DDL + catalog rows), append the build-log row holding BOTH forms.  All of
 * it happens in the caller's transaction: an instruction fully applies or
 * fully rolls back (the caller commits).
 * <br><br>
 * Build application is serialized per tenant by a transaction-scoped advisory
 * lock, so two administrators can never interleave DDL, and the build-log
 * sequence stays dense.
 */
public final class BuildEngine {

    private BuildEngine() {}

    /**
     * Validate, apply, and log one instruction.  Throws {@link BuildException}
     * (every problem, none applied) on a rejected batch.  Returns
     * <code>{seq, ops}</code> — the assigned build-log sequence and the
     * NORMALIZED ops as applied and logged.  The caller commits (or rolls
     * back on any thrown error).
     */
    public static JSONObject applyInstruction(Connection db, Actor actor, String instructionText,
                                              JSONArray ops) throws Exception {
        actor.require(db, Permissions.ADMIN);
        lockTenantBuild(db);

        Catalog copy = Catalog.get(db).copy();
        OpValidator.validate(copy, ops);   // throws with every problem; normalizes ops in place

        for (int i = 0; i < ops.length(); i++)
            SchemaEngine.apply(db, ops.getJSONObject(i));

        Record max = db.fetchOne("select coalesce(max(seq), 0) n from app_build_log");
        int seq = max.getInt("n") + 1;
        Record log = db.newRecord("app_build_log");
        log.set("seq", seq);
        log.set("instruction_text", instructionText == null ? "" : instructionText);
        log.set("ops_json", ops.toString());
        log.set("applied_by", actor.getUsername());
        log.addRecord();

        AuditService.success(db, actor, "app.build", "app_build_log", (long) seq,
                summarize(instructionText, ops));

        JSONObject out = new JSONObject();
        out.put("seq", seq);
        out.put("ops", ops);
        return out;
    }

    /**
     * Serialize build application per tenant: a transaction-scoped advisory
     * lock keyed on the current schema, released automatically at
     * commit/rollback.
     */
    private static void lockTenantBuild(Connection db) throws Exception {
        try (Statement st = db.getSQLConnection().createStatement()) {
            st.execute("select pg_advisory_xact_lock(hashtext(current_schema()), 424242)");
        }
    }

    private static String summarize(String instructionText, JSONArray ops) {
        StringBuilder kinds = new StringBuilder();
        for (int i = 0; i < ops.length(); i++) {
            if (kinds.length() > 0)
                kinds.append(',');
            kinds.append(ops.getJSONObject(i).getString("op", "?"));
        }
        String text = instructionText == null ? "" : instructionText;
        if (text.length() > 200)
            text = text.substring(0, 200) + "...";
        return kinds + " | " + text;
    }
}
