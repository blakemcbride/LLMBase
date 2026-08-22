package com.llmbase.builder;

import java.sql.Statement;
import java.util.List;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.data.FieldCrypto;

/**
 * Applies one NORMALIZED build op (see {@link OpValidator}) to the current
 * tenant schema: the DDL on the dynamic <code>d_*</code> tables plus the
 * catalog rows describing it — all inside the caller's transaction, so an
 * instruction either fully applies or fully rolls back (PostgreSQL DDL is
 * transactional).  Identifiers come exclusively from the validator-sanitized
 * ops; values are always parameterized.
 */
public final class SchemaEngine {

    private SchemaEngine() {}

    /** Apply one validated, normalized op. */
    public static void apply(Connection db, JSONObject op) throws Exception {
        switch (op.getString("op")) {
            case "define_entity":          defineEntity(db, op); break;
            case "add_field":              addField(db, op); break;
            case "alter_field":            alterField(db, op); break;
            case "rename_field":           renameField(db, op); break;
            case "remove_field":           removeField(db, op); break;
            case "drop_field_data":        dropFieldData(db, op); break;
            case "define_lookup":          defineLookup(db, op); break;
            case "define_relationship":    defineRelationship(db, op); break;
            case "remove_relationship":    removeRelationship(db, op); break;
            case "drop_relationship_data": dropRelationshipData(db, op); break;
            case "define_form":            defineForm(db, op); break;
            case "reorder_form_fields":    reorderFormFields(db, op); break;
            case "set_form_scope":         setFormScope(db, op); break;
            case "add_nav_item":           addNavItem(db, op); break;
            case "remove_nav_item":        removeNavItem(db, op); break;
            case "rename_entity":          renameEntity(db, op); break;
            case "alter_entity":           alterEntity(db, op); break;
            case "remove_entity":          removeEntity(db, op); break;
            case "drop_entity_data":       dropEntityData(db, op); break;
            default:
                throw new BuildException("unknown operation '" + op.getString("op") + "'");
        }
    }

    // ------------------------------------------------------------------- ops

    private static void defineEntity(Connection db, JSONObject op) throws Exception {
        String name = op.getString("name");
        String tableName = "d_" + name;

        Record entity = db.newRecord("app_entity");
        entity.set("name", name);
        entity.set("label", op.getString("label"));
        entity.set("table_name", tableName);
        entity.set("label_field", op.getString("label_field", null));
        long entityId = ((Number) entity.addRecordAutoInc()).longValue();

        StringBuilder ddl = new StringBuilder("create table " + tableName + " (");
        ddl.append("id bigint generated always as identity primary key, ");
        ddl.append("created_at timestamp not null default current_timestamp, ");
        ddl.append("updated_at timestamp");
        JSONArray fields = op.getJSONArray("fields", true);
        for (int i = 0; i < fields.length(); i++) {
            JSONObject spec = fields.getJSONObject(i);
            ddl.append(", ").append(spec.getString("name")).append(' ')
                    .append(columnDdl(db, spec));
        }
        ddl.append(")");
        ddl(db, ddl.toString());

        for (int i = 0; i < fields.length(); i++)
            insertFieldRow(db, entityId, fields.getJSONObject(i), i + 1);
    }

    private static void addField(Connection db, JSONObject op) throws Exception {
        Record entity = entityByName(db, op.getString("entity"));
        long entityId = entity.getLong("entity_id");
        JSONObject spec = op.getJSONObject("field");

        ddl(db, "alter table " + entity.getString("table_name")
                + " add column " + spec.getString("name") + " " + columnDdl(db, spec));

        Record max = db.fetchOne("select coalesce(max(display_order), 0) n from app_field where entity_id = ?",
                entityId);
        long fieldId = insertFieldRow(db, entityId, spec, max.getInt("n") + 1);

        //  The new field joins every form of the entity (at the end).
        for (Record form : db.fetchAll("select form_id from app_form where entity_id = ?", entityId)) {
            Record fmax = db.fetchOne("select coalesce(max(display_order), 0) n from app_form_field "
                    + "where form_id = ?", form.getLong("form_id"));
            Record ff = db.newRecord("app_form_field");
            ff.set("form_id", form.getLong("form_id"));
            ff.set("field_id", fieldId);
            ff.set("display_order", fmax.getInt("n") + 1);
            ff.addRecord();
        }
    }

    private static void alterField(Connection db, JSONObject op) throws Exception {
        Record entity = entityByName(db, op.getString("entity"));
        Record field = fieldByName(db, entity.getLong("entity_id"), op.getString("field"));
        JSONObject set = op.getJSONObject("set");
        if (set.has("label"))
            db.execute("update app_field set label = ? where field_id = ?",
                    set.getString("label"), field.getLong("field_id"));
        if (set.has("required"))
            db.execute("update app_field set required = ? where field_id = ?",
                    set.getBoolean("required"), field.getLong("field_id"));
        if (set.has("encrypted")  &&  set.getBoolean("encrypted")  &&  !field.getBoolean("encrypted")) {
            //  One-way plain → encrypted (D-M8): re-write every existing value
            //  in this same transaction.
            String table = entity.getString("table_name");
            String column = field.getString("name");
            List<Record> rows = db.fetchAll("select id, " + column + " from " + table
                    + " where " + column + " is not null");
            for (Record row : rows)
                db.execute("update " + table + " set " + column + " = ? where id = ?",
                        FieldCrypto.encrypt(row.getString(column)), row.getLong("id"));
            db.execute("update app_field set encrypted = true where field_id = ?",
                    field.getLong("field_id"));
        }
    }

    private static void renameField(Connection db, JSONObject op) throws Exception {
        Record entity = entityByName(db, op.getString("entity"));
        String from = op.getString("from");
        String to = op.getString("to");
        ddl(db, "alter table " + entity.getString("table_name")
                + " rename column " + from + " to " + to);
        db.execute("update app_field set name = ? where entity_id = ? and name = ?",
                to, entity.getLong("entity_id"), from);
        if (from.equals(entity.getString("label_field")))
            db.execute("update app_entity set label_field = ? where entity_id = ?",
                    to, entity.getLong("entity_id"));
    }

    private static void removeField(Connection db, JSONObject op) throws Exception {
        Record entity = entityByName(db, op.getString("entity"));
        String name = op.getString("field");
        db.execute("update app_field set active = false where entity_id = ? and name = ?",
                entity.getLong("entity_id"), name);
        if (name.equals(entity.getString("label_field")))
            db.execute("update app_entity set label_field = null where entity_id = ?",
                    entity.getLong("entity_id"));
    }

    private static void dropFieldData(Connection db, JSONObject op) throws Exception {
        Record entity = entityByName(db, op.getString("entity"));
        String name = op.getString("field");
        ddl(db, "alter table " + entity.getString("table_name") + " drop column " + name);
        //  The app_form_field rows cascade from the field row.
        db.execute("delete from app_field where entity_id = ? and name = ?",
                entity.getLong("entity_id"), name);
        if (name.equals(entity.getString("label_field")))
            db.execute("update app_entity set label_field = null where entity_id = ?",
                    entity.getLong("entity_id"));
    }

    private static void defineLookup(Connection db, JSONObject op) throws Exception {
        Record lookup = db.newRecord("app_lookup");
        lookup.set("name", op.getString("name"));
        long lookupId = ((Number) lookup.addRecordAutoInc()).longValue();
        JSONArray values = op.getJSONArray("values");
        for (int i = 0; i < values.length(); i++) {
            JSONObject v = values.getJSONObject(i);
            Record row = db.newRecord("app_lookup_value");
            row.set("lookup_id", lookupId);
            row.set("value", v.getString("value").trim());
            row.set("label", v.getString("label"));
            row.set("display_order", i + 1);
            row.addRecord();
        }
    }

    private static void defineRelationship(Connection db, JSONObject op) throws Exception {
        Record from = entityByName(db, op.getString("from"));
        Record to = entityByName(db, op.getString("to"));
        String junction = op.getString("junction_table");
        String fromColumn = op.getString("from_column");
        String toColumn = op.getString("to_column");

        ddl(db, "create table " + junction + " ("
                + "id bigint generated always as identity primary key, "
                + fromColumn + " bigint not null references " + from.getString("table_name")
                + "(id) on delete cascade, "
                + toColumn + " bigint not null references " + to.getString("table_name")
                + "(id) on delete cascade, "
                + "unique (" + fromColumn + ", " + toColumn + "))");

        Record rel = db.newRecord("app_relationship");
        rel.set("name", op.getString("name"));
        rel.set("kind", op.getString("kind"));
        rel.set("from_entity_id", from.getLong("entity_id"));
        rel.set("to_entity_id", to.getLong("entity_id"));
        rel.set("junction_table", junction);
        rel.set("from_column", fromColumn);
        rel.set("to_column", toColumn);
        rel.addRecord();
    }

    private static void removeRelationship(Connection db, JSONObject op) throws Exception {
        db.execute("update app_relationship set active = false where name = ?", op.getString("name"));
    }

    private static void dropRelationshipData(Connection db, JSONObject op) throws Exception {
        Record rel = db.fetchOne("select * from app_relationship where name = ?", op.getString("name"));
        ddl(db, "drop table " + rel.getString("junction_table"));
        db.execute("delete from app_relationship where name = ?", op.getString("name"));
    }

    private static void defineForm(Connection db, JSONObject op) throws Exception {
        Record entity = entityByName(db, op.getString("entity"));
        Record form = db.newRecord("app_form");
        form.set("name", op.getString("name"));
        form.set("entity_id", entity.getLong("entity_id"));
        form.set("label", op.getString("label"));
        long formId = ((Number) form.addRecordAutoInc()).longValue();

        List<Record> fields;
        if (op.has("fields")) {
            JSONArray names = op.getJSONArray("fields");
            fields = new java.util.ArrayList<>();
            for (int i = 0; i < names.length(); i++)
                fields.add(fieldByName(db, entity.getLong("entity_id"), names.getString(i)));
        } else
            fields = db.fetchAll("select * from app_field where entity_id = ? and active "
                    + "order by display_order", entity.getLong("entity_id"));
        int order = 0;
        for (Record field : fields) {
            Record ff = db.newRecord("app_form_field");
            ff.set("form_id", formId);
            ff.set("field_id", field.getLong("field_id"));
            ff.set("display_order", ++order);
            ff.addRecord();
        }

        String scopeField = op.getString("scope_field", "");
        if (!scopeField.trim().isEmpty())
            db.execute("update app_form set scope_field_id = ? where form_id = ?",
                    fieldByName(db, entity.getLong("entity_id"), scopeField).getLong("field_id"),
                    formId);
    }

    /** Set (or clear, when 'field' is empty) the form's master selector. */
    private static void setFormScope(Connection db, JSONObject op) throws Exception {
        Record form = db.fetchOne("select * from app_form where name = ?", op.getString("form"));
        if (form == null)
            throw new BuildException("no form '" + op.getString("form") + "'");
        String fieldName = op.getString("field", "");
        Long scopeId = null;
        if (!fieldName.trim().isEmpty())
            scopeId = fieldByName(db, form.getLong("entity_id"), fieldName).getLong("field_id");
        db.execute("update app_form set scope_field_id = ? where form_id = ?",
                scopeId, form.getLong("form_id"));
    }

    private static void reorderFormFields(Connection db, JSONObject op) throws Exception {
        Record form = db.fetchOne("select * from app_form where name = ?", op.getString("form"));
        long formId = form.getLong("form_id");
        JSONArray order = op.getJSONArray("order");
        int n = 0;
        for (int i = 0; i < order.length(); i++) {
            Record field = fieldByName(db, form.getLong("entity_id"), order.getString(i));
            db.execute("update app_form_field set display_order = ? where form_id = ? and field_id = ?",
                    ++n, formId, field.getLong("field_id"));
        }
        //  Rows not in the given order (soft-removed fields) keep their relative
        //  order after the active ones.
        List<Record> rest = db.fetchAll(
                "select ff.field_id from app_form_field ff join app_field f on f.field_id = ff.field_id "
                + "where ff.form_id = ? and not f.active order by ff.display_order", formId);
        for (Record row : rest)
            db.execute("update app_form_field set display_order = ? where form_id = ? and field_id = ?",
                    ++n, formId, row.getLong("field_id"));
    }

    private static void addNavItem(Connection db, JSONObject op) throws Exception {
        Record form = db.fetchOne("select * from app_form where name = ?", op.getString("form"));
        Record max = db.fetchOne("select coalesce(max(display_order), 0) n from app_nav");
        Record nav = db.newRecord("app_nav");
        nav.set("label", op.getString("label"));
        nav.set("form_id", form.getLong("form_id"));
        nav.set("display_order", max.getInt("n") + 1);
        nav.addRecord();
    }

    private static void removeNavItem(Connection db, JSONObject op) throws Exception {
        Record form = db.fetchOne("select * from app_form where name = ?", op.getString("form"));
        db.execute("delete from app_nav where form_id = ?", form.getLong("form_id"));
    }

    private static void renameEntity(Connection db, JSONObject op) throws Exception {
        Record entity = entityByName(db, op.getString("from"));
        String to = op.getString("to");
        ddl(db, "alter table " + entity.getString("table_name") + " rename to d_" + to);
        db.execute("update app_entity set name = ?, table_name = ? where entity_id = ?",
                to, "d_" + to, entity.getLong("entity_id"));
    }

    private static void alterEntity(Connection db, JSONObject op) throws Exception {
        Record entity = entityByName(db, op.getString("name"));
        JSONObject set = op.getJSONObject("set");
        if (set.has("label"))
            db.execute("update app_entity set label = ? where entity_id = ?",
                    set.getString("label"), entity.getLong("entity_id"));
        if (set.has("label_field"))
            db.execute("update app_entity set label_field = ? where entity_id = ?",
                    set.getString("label_field"), entity.getLong("entity_id"));
    }

    private static void removeEntity(Connection db, JSONObject op) throws Exception {
        Record entity = entityByName(db, op.getString("name"));
        long entityId = entity.getLong("entity_id");
        db.execute("update app_entity set active = false where entity_id = ?", entityId);
        db.execute("delete from app_nav where form_id in (select form_id from app_form where entity_id = ?)",
                entityId);
        db.execute("update app_form set active = false where entity_id = ?", entityId);
    }

    private static void dropEntityData(Connection db, JSONObject op) throws Exception {
        Record entity = db.fetchOne("select * from app_entity where name = ?", op.getString("name"));
        ddl(db, "drop table " + entity.getString("table_name"));
        //  app_field, app_form (and through it app_form_field, app_nav) cascade.
        db.execute("delete from app_entity where entity_id = ?", entity.getLong("entity_id"));
    }

    // ---------------------------------------------------------------- helpers

    private static String columnDdl(Connection db, JSONObject spec) throws Exception {
        String type = spec.getString("type");
        String refTable = null;
        if ("reference".equals(type))
            refTable = entityByName(db, spec.getString("entity")).getString("table_name");
        return TypeSystem.columnDdl(type, refTable);
    }

    private static long insertFieldRow(Connection db, long entityId, JSONObject spec, int order)
            throws Exception {
        Record field = db.newRecord("app_field");
        field.set("entity_id", entityId);
        field.set("name", spec.getString("name"));
        field.set("label", spec.getString("label"));
        field.set("type", spec.getString("type"));
        field.set("required", spec.getBoolean("required", false));
        field.set("encrypted", spec.getBoolean("encrypted", false));
        if ("lookup".equals(spec.getString("type"))) {
            Record lookup = db.fetchOne("select lookup_id from app_lookup where name = ?",
                    spec.getString("lookup"));
            field.set("lookup_id", lookup.getLong("lookup_id"));
        }
        if ("reference".equals(spec.getString("type")))
            field.set("ref_entity_id", entityByName(db, spec.getString("entity")).getLong("entity_id"));
        field.set("display_order", order);
        return ((Number) field.addRecordAutoInc()).longValue();
    }

    private static Record entityByName(Connection db, String name) throws Exception {
        Record entity = db.fetchOne("select * from app_entity where name = ?", name);
        if (entity == null)
            throw new BuildException("no entity '" + name + "'");
        return entity;
    }

    private static Record fieldByName(Connection db, long entityId, String name) throws Exception {
        Record field = db.fetchOne("select * from app_field where entity_id = ? and name = ?",
                entityId, name);
        if (field == null)
            throw new BuildException("no field '" + name + "'");
        return field;
    }

    /**
     * Execute DDL with a plain Statement (simple query protocol), inside the
     * caller's transaction.  The SQL is engine-built from validator-approved
     * identifiers only.
     */
    private static void ddl(Connection db, String sql) throws Exception {
        try (Statement st = db.getSQLConnection().createStatement()) {
            st.execute(sql);
        }
    }
}
