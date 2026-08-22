package com.llmbase.data;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.catalog.Catalog;
import com.llmbase.security.Actor;
import com.llmbase.security.AuditService;
import com.llmbase.security.Permissions;

/**
 * The generic data service (LLMBase-Spec.md §6.4): ONE service for every built
 * entity, driven entirely by the catalog — list/get/save/delete plus junction
 * assignment, with type coercion, required validation, lookup/reference
 * checks, field encryption, permission checks, and audit.  This is where
 * "I enter employees" lands; no per-entity code exists anywhere.
 * <br><br>
 * v1 permissions (D-M10): <code>llmbase.read</code> to read,
 * <code>llmbase.write</code> to mutate, for every entity.  Encrypted fields are
 * decrypted only here, are excluded from search, and are masked in list
 * results only by the UI (the service returns them decrypted to authorized
 * callers).
 */
public final class DynamicDataService {

    /** The most rows list() returns. */
    public static final int LIST_LIMIT = 1000;

    private DynamicDataService() {}

    // ------------------------------------------------------------------ reads

    /**
     * Rows of one entity: <code>[{id, &lt;field&gt;: value...}]</code>, encrypted
     * fields decrypted, ordered by the entity's label field (then id).  A
     * non-empty <code>search</code> filters by case-insensitive substring over
     * the unencrypted text/longtext/lookup fields.
     */
    public static JSONArray list(Connection db, Actor actor, String entityName, String search)
            throws Exception {
        return list(db, actor, entityName, search, null, null);
    }

    /**
     * Rows of one entity, optionally restricted to one parent — the scoped-form
     * ("select the client first") read.  <code>scopeField</code> must name an active
     * <code>reference</code> field of the entity, and only its name reaches the SQL
     * text after that check; the value is always bound as a parameter.  A null
     * <code>scopeField</code> lists everything, exactly as
     * {@link #list(Connection, Actor, String, String)} does.
     */
    public static JSONArray list(Connection db, Actor actor, String entityName, String search,
                                 String scopeField, Long scopeValue) throws Exception {
        actor.require(db, Permissions.READ);
        Catalog cat = Catalog.get(db);
        Catalog.Entity entity = requireEntity(db, entityName);
        List<Catalog.Field> fields = activeFields(entity);
        Catalog.Field scope = scopeField(entity, scopeField);

        //  Reference fields also carry the referenced record's label as
        //  <field>_label, so a grid shows "Engineering", not a raw id.
        StringBuilder sql = new StringBuilder("select t.id");
        StringBuilder joins = new StringBuilder();
        int joinN = 0;
        for (Catalog.Field f : fields) {
            sql.append(", t.").append(f.name);
            if ("reference".equals(f.type)) {
                Catalog.Entity target = cat.entities.get(f.refEntity);
                if (target != null  &&  target.labelField != null) {
                    String alias = "rj" + (++joinN);
                    sql.append(", ").append(alias).append('.').append(target.labelField)
                            .append(" as ").append(f.name).append("_label");
                    joins.append(" left join ").append(target.tableName).append(' ')
                            .append(alias).append(" on ").append(alias).append(".id = t.")
                            .append(f.name);
                }
            }
        }
        sql.append(" from ").append(entity.tableName).append(" t").append(joins);
        List<Object> args = new ArrayList<>();
        List<String> conditions = new ArrayList<>();
        if (scope != null) {
            conditions.add("t." + scope.name + " = ?");
            args.add(scopeValue);
        }
        if (search != null  &&  !search.trim().isEmpty()) {
            StringBuilder where = new StringBuilder();
            for (Catalog.Field f : fields) {
                if (!com.llmbase.builder.TypeSystem.SEARCHABLE.contains(f.type)  ||  f.encrypted)
                    continue;
                if (where.length() > 0)
                    where.append(" or ");
                where.append("lower(t.").append(f.name).append(") like ?");
                args.add("%" + search.trim().toLowerCase() + "%");
            }
            if (where.length() > 0)
                conditions.add("(" + where + ")");
        }
        if (!conditions.isEmpty())
            sql.append(" where ").append(String.join(" and ", conditions));
        if (entity.labelField != null)
            sql.append(" order by lower(t.").append(entity.labelField).append("), t.id");
        else
            sql.append(" order by t.id");
        sql.append(" limit ").append(LIST_LIMIT);

        JSONArray rows = db.fetchAllJSON(sql.toString(), args.toArray());
        for (int i = 0; i < rows.length(); i++)
            decryptRow(rows.getJSONObject(i), fields);
        return rows;
    }

    /** One row by id (decrypted, active fields only), or null. */
    public static JSONObject get(Connection db, Actor actor, String entityName, long id)
            throws Exception {
        actor.require(db, Permissions.READ);
        Catalog.Entity entity = requireEntity(db, entityName);
        List<Catalog.Field> fields = activeFields(entity);
        StringBuilder sql = new StringBuilder("select id, created_at, updated_at");
        for (Catalog.Field f : fields)
            sql.append(", ").append(f.name);
        sql.append(" from ").append(entity.tableName).append(" where id = ?");
        JSONArray rows = db.fetchAllJSON(sql.toString(), id);
        if (rows.length() == 0)
            return null;
        JSONObject row = rows.getJSONObject(0);
        decryptRow(row, fields);
        return row;
    }

    /**
     * The label shown when a record is referenced: its label field's value,
     * else "#id".
     */
    public static String labelOf(Connection db, Catalog.Entity entity, long id) throws Exception {
        if (entity.labelField != null) {
            Record row = db.fetchOne("select " + entity.labelField + " from "
                    + entity.tableName + " where id = ?", id);
            if (row != null  &&  row.getString(entity.labelField) != null)
                return row.getString(entity.labelField);
        }
        return "#" + id;
    }

    /**
     * Reference choices for building a dropdown over an entity's records:
     * <code>[{id, label}]</code> ordered by label.
     */
    public static JSONArray choices(Connection db, Actor actor, String entityName) throws Exception {
        actor.require(db, Permissions.READ);
        Catalog.Entity entity = requireEntity(db, entityName);
        String labelExpr = entity.labelField != null
                ? entity.labelField : "'#' || id";
        return db.fetchAllJSON("select id, " + labelExpr + " as label from " + entity.tableName
                + " order by 2, id limit " + LIST_LIMIT);
    }

    // ---------------------------------------------------------------- writes

    /**
     * Create (id null) or update one record.  Values are validated and coerced
     * per the catalog: unknown fields rejected, required enforced (all present
     * on create; never blanked on update), lookup values and references
     * checked, encrypted fields encrypted.  Returns the record id.
     */
    public static long save(Connection db, Actor actor, String entityName, Long id,
                            JSONObject values) throws Exception {
        actor.require(db, Permissions.WRITE);
        Catalog.Entity entity = requireEntity(db, entityName);
        List<Catalog.Field> fields = activeFields(entity);
        if (values == null)
            values = new JSONObject();

        for (String key : values.keySet()) {
            boolean known = false;
            for (Catalog.Field f : fields)
                if (f.name.equals(key)) {
                    known = true;
                    break;
                }
            if (!known)
                throw new Exception("'" + key + "' is not a field of " + entityName);
        }

        Record rec;
        boolean creating = id == null;
        if (creating)
            rec = db.newRecord(entity.tableName);
        else {
            rec = db.fetchOne("select * from " + entity.tableName + " where id = ?", id);
            if (rec == null)
                throw new Exception(entityName + " #" + id + " does not exist");
        }

        List<String> touched = new ArrayList<>();
        for (Catalog.Field f : fields) {
            if (!values.has(f.name)) {
                if (creating  &&  f.required)
                    throw new Exception("'" + f.label + "' is required");
                continue;
            }
            Object coerced = coerce(db, f, values.get(f.name));
            if (coerced == null  &&  f.required)
                throw new Exception("'" + f.label + "' is required");
            if (coerced instanceof java.util.Date)
                rec.setDateTime(f.name, (java.util.Date) coerced);
            else
                rec.set(f.name, coerced);
            touched.add(f.name);
        }

        long savedId;
        if (creating)
            savedId = ((Number) rec.addRecordAutoInc()).longValue();
        else {
            rec.setDateTime("updated_at", new java.util.Date());
            rec.update();
            savedId = id;
        }
        //  Values stay out of the audit trail (they may be sensitive); the
        //  touched field names tell the story.
        AuditService.success(db, actor, "app." + entityName + (creating ? ".create" : ".update"),
                entityName, savedId, String.join(",", touched));
        return savedId;
    }

    /** Delete one record.  A record other records reference cannot be deleted. */
    public static void delete(Connection db, Actor actor, String entityName, long id)
            throws Exception {
        actor.require(db, Permissions.WRITE);
        Catalog.Entity entity = requireEntity(db, entityName);
        try {
            db.execute("delete from " + entity.tableName + " where id = ?", id);
        } catch (Exception e) {
            //  A referencing row blocks the delete (FK) — report it usefully.
            db.rollback();
            throw new Exception("Cannot delete " + entityName + " #" + id
                    + ": other records still reference it");
        }
        AuditService.success(db, actor, "app." + entityName + ".delete", entityName, id, null);
    }

    // -------------------------------------------------------------- junctions

    /**
     * The records assigned through a relationship to one 'from' record:
     * <code>[{id, label}]</code> of the 'to' entity.
     */
    public static JSONArray junctionList(Connection db, Actor actor, String relationshipName,
                                         long fromId) throws Exception {
        actor.require(db, Permissions.READ);
        Catalog.Relationship rel = requireRelationship(db, relationshipName);
        Catalog.Entity to = Catalog.get(db).entities.get(rel.toEntity);
        String labelExpr = to.labelField != null ? "t." + to.labelField : "'#' || t.id";
        return db.fetchAllJSON("select t.id, " + labelExpr + " as label from " + rel.junctionTable
                + " j join " + to.tableName + " t on t.id = j." + rel.toColumn
                + " where j." + rel.fromColumn + " = ? order by 2, t.id", fromId);
    }

    /**
     * Replace one 'from' record's assignments with exactly the given 'to' ids.
     */
    public static void junctionSet(Connection db, Actor actor, String relationshipName,
                                   long fromId, List<Long> toIds) throws Exception {
        actor.require(db, Permissions.WRITE);
        Catalog.Relationship rel = requireRelationship(db, relationshipName);
        db.execute("delete from " + rel.junctionTable + " where " + rel.fromColumn + " = ?", fromId);
        java.util.LinkedHashSet<Long> distinct = new java.util.LinkedHashSet<>(toIds);
        for (Long toId : distinct)
            db.execute("insert into " + rel.junctionTable + " (" + rel.fromColumn + ", "
                    + rel.toColumn + ") values (?, ?)", fromId, toId);
        AuditService.success(db, actor, "app." + relationshipName + ".assign",
                rel.fromEntity, fromId, distinct.size() + " assignment(s)");
    }

    // ---------------------------------------------------------------- helpers

    private static Catalog.Entity requireEntity(Connection db, String entityName) throws Exception {
        Catalog.Entity entity = Catalog.get(db).activeEntity(
                entityName == null ? "" : entityName.toLowerCase());
        if (entity == null)
            throw new Exception("Unknown entity: " + entityName);
        return entity;
    }

    private static Catalog.Relationship requireRelationship(Connection db, String name)
            throws Exception {
        Catalog.Relationship rel = Catalog.get(db).relationships.get(
                name == null ? "" : name.toLowerCase());
        if (rel == null  ||  !rel.active)
            throw new Exception("Unknown relationship: " + name);
        return rel;
    }

    /**
     * The entity's active reference field of the given name — the only kind of field a
     * caller may scope a list by.  Returns null when no scope was asked for; throws when
     * one was asked for and is not a usable reference field, so an unchecked name can
     * never reach the SQL text.
     */
    private static Catalog.Field scopeField(Catalog.Entity entity, String name) throws Exception {
        if (name == null  ||  name.trim().isEmpty())
            return null;
        Catalog.Field f = entity.field(name.trim().toLowerCase());
        if (f == null  ||  !f.active  ||  !"reference".equals(f.type))
            throw new Exception("Unknown scope field: " + name);
        return f;
    }

    private static List<Catalog.Field> activeFields(Catalog.Entity entity) {
        List<Catalog.Field> out = new ArrayList<>();
        for (Catalog.Field f : entity.fields)
            if (f.active)
                out.add(f);
        return out;
    }

    private static void decryptRow(JSONObject row, List<Catalog.Field> fields) throws Exception {
        for (Catalog.Field f : fields)
            if (f.encrypted  &&  !row.isNull(f.name))
                row.put(f.name, FieldCrypto.decrypt(row.getString(f.name)));
    }

    /**
     * Coerce one incoming value to its field's storage form.  JSON null and
     * the empty string mean "no value" (null).
     */
    private static Object coerce(Connection db, Catalog.Field f, Object raw) throws Exception {
        if (raw == null  ||  (raw instanceof String  &&  ((String) raw).trim().isEmpty()))
            return null;
        switch (f.type) {
            case "text":
            case "longtext": {
                String s = raw.toString();
                return f.encrypted ? FieldCrypto.encrypt(s) : s;
            }
            case "integer":
            case "date":
            case "time":
                return intOf(f, raw);
            case "money":
                return decimalOf(f, raw).setScale(2, RoundingMode.HALF_UP);
            case "decimal":
                return decimalOf(f, raw).setScale(6, RoundingMode.HALF_UP);
            case "datetime": {
                if (raw instanceof Number)
                    return new java.util.Date(((Number) raw).longValue());
                throw new Exception("'" + f.label + "' must be a datetime (epoch milliseconds)");
            }
            case "boolean": {
                if (raw instanceof Boolean)
                    return raw;
                String s = raw.toString().trim().toLowerCase();
                if ("true".equals(s)  ||  "y".equals(s)  ||  "yes".equals(s)  ||  "1".equals(s))
                    return Boolean.TRUE;
                if ("false".equals(s)  ||  "n".equals(s)  ||  "no".equals(s)  ||  "0".equals(s))
                    return Boolean.FALSE;
                throw new Exception("'" + f.label + "' must be true or false");
            }
            case "lookup": {
                String s = raw.toString();
                Catalog.Lookup lookup = Catalog.get(db).lookups.get(f.lookup);
                if (lookup == null  ||  !lookup.values.containsKey(s))
                    throw new Exception("'" + s + "' is not a valid choice for '" + f.label + "'");
                return s;
            }
            case "reference": {
                long refId = (long) intOfLong(f, raw);
                Catalog.Entity target = Catalog.get(db).entities.get(f.refEntity);
                if (target == null
                        ||  db.fetchOne("select id from " + target.tableName + " where id = ?", refId) == null)
                    throw new Exception("'" + f.label + "': no " + f.refEntity + " #" + refId);
                return refId;
            }
            default:
                throw new Exception("Unsupported field type: " + f.type);
        }
    }

    private static int intOf(Catalog.Field f, Object raw) throws Exception {
        return (int) intOfLong(f, raw);
    }

    private static long intOfLong(Catalog.Field f, Object raw) throws Exception {
        if (raw instanceof Number)
            return ((Number) raw).longValue();
        try {
            return Long.parseLong(raw.toString().trim());
        } catch (NumberFormatException e) {
            throw new Exception("'" + f.label + "' must be a number");
        }
    }

    private static BigDecimal decimalOf(Catalog.Field f, Object raw) throws Exception {
        try {
            return new BigDecimal(raw.toString().trim());
        } catch (NumberFormatException e) {
            throw new Exception("'" + f.label + "' must be a number");
        }
    }
}
