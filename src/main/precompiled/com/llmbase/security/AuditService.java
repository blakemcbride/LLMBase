package com.llmbase.security;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONObject;

import com.llmbase.util.Json;

/**
 * The system audit trail (<code>llm_audit</code>, inside each tenant schema — audit is
 * per-tenant structurally).  Every mutating engine operation records an entry: actor,
 * action, target, arguments summary, and result status.  Permission denials are
 * recorded too ({@link Actor#require}).
 */
public class AuditService {

    private static final Logger logger = LogManager.getLogger(AuditService.class);

    /**
     * Record an audit entry.  Best-effort by design: an audit-write failure is logged
     * but never breaks the business operation (the append-only event stream remains the
     * user-visible record).
     */
    public static void record(Connection db, String actor, String action, String targetType,
                              String targetId, String argsSummary, String resultStatus,
                              JSONObject detail) {
        try {
            Record rec = db.newRecord("llm_audit");
            rec.set("actor", actor);
            rec.set("action", action);
            rec.set("target_type", targetType);
            rec.set("target_id", targetId);
            rec.set("args_summary", truncate(argsSummary, 500));
            rec.set("result_status", resultStatus);
            rec.set("detail_json", Json.toDb(detail));
            rec.addRecord();
        } catch (Exception e) {
            logger.error("Audit write failed for action " + action, e);
        }
    }

    /** Convenience for successful mutations. */
    public static void success(Connection db, Actor actor, String action, String targetType,
                               long targetId, String argsSummary) {
        record(db, actor.getUsername(), action, targetType, String.valueOf(targetId), argsSummary, "ok", null);
    }

    private static String truncate(String s, int max) {
        if (s == null  ||  s.length() <= max)
            return s;
        return s.substring(0, max);
    }
}
