package com.llmbase.catalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;

/**
 * The in-memory application catalog for one tenant: the metadata describing the
 * BUILT application — entities with their fields, lookups, relationships, forms,
 * and navigation (LLMBase-Spec.md §6.1).  Loaded from the <code>app_*</code>
 * tables of the connection's current schema.
 * <br><br>
 * Names are the identity everywhere (ops reference names, never ids); all maps
 * are keyed by canonical (lowercase snake_case) name.  Inactive (soft-removed)
 * elements are loaded too — they still exist structurally — and consumers filter
 * on the active flags.
 * <br><br>
 * Caching: one catalog per schema, validated on every {@link #get} against
 * <code>max(app_build_log.seq)</code> — a build in this or any other connection
 * bumps the sequence, so staleness is impossible and no explicit invalidation
 * is needed.  The validator mutates a {@link #copy()} while simulating a batch;
 * the cached instance is never mutated.
 */
public final class Catalog {

    public static final class Field {
        public long id;
        public String name;
        public String label;
        public String type;          // TypeSystem.TYPES
        public boolean required;
        public boolean encrypted;
        public String lookup;        // lookup name, type lookup only
        public String refEntity;     // entity name, type reference only
        public int order;
        public boolean active;

        Field copy() {
            Field f = new Field();
            f.id = id; f.name = name; f.label = label; f.type = type;
            f.required = required; f.encrypted = encrypted; f.lookup = lookup;
            f.refEntity = refEntity; f.order = order; f.active = active;
            return f;
        }
    }

    public static final class Entity {
        public long id;
        public String name;
        public String label;
        public String tableName;     // d_<name> at creation; stable across renames? no — renamed with the entity
        public String labelField;    // field name shown when a record is referenced (null = none)
        public boolean active;
        public final List<Field> fields = new ArrayList<>();

        public Field field(String fieldName) {
            for (Field f : fields)
                if (f.name.equals(fieldName))
                    return f;
            return null;
        }

        Entity copy() {
            Entity e = new Entity();
            e.id = id; e.name = name; e.label = label; e.tableName = tableName;
            e.labelField = labelField; e.active = active;
            for (Field f : fields)
                e.fields.add(f.copy());
            return e;
        }
    }

    public static final class Lookup {
        public long id;
        public String name;
        /** value → label, in display order. */
        public final LinkedHashMap<String, String> values = new LinkedHashMap<>();

        Lookup copy() {
            Lookup l = new Lookup();
            l.id = id; l.name = name;
            l.values.putAll(values);
            return l;
        }
    }

    public static final class Relationship {
        public long id;
        public String name;
        public String kind;          // many_to_many
        public String fromEntity;    // entity name
        public String toEntity;      // entity name
        public String junctionTable; // d_<name>
        public String fromColumn;    // fixed at creation; entity renames never touch them
        public String toColumn;
        public boolean active;

        Relationship copy() {
            Relationship r = new Relationship();
            r.id = id; r.name = name; r.kind = kind; r.fromEntity = fromEntity;
            r.toEntity = toEntity; r.junctionTable = junctionTable;
            r.fromColumn = fromColumn; r.toColumn = toColumn; r.active = active;
            return r;
        }
    }

    public static final class Form {
        public long id;
        public String name;
        public String label;
        public String entity;        // entity name
        public boolean active;
        /**
         * The master selector: a reference field of this form's entity that the screen
         * puts above the grid and requires before anything else works — the grid shows
         * only the selected parent's records and new records inherit it.  Null when the
         * form is a plain list of everything.
         */
        public String scopeField;    // field name, type reference (null = none)
        /** field names on the form, in display order (including soft-removed fields; render filters). */
        public final List<String> fieldOrder = new ArrayList<>();

        Form copy() {
            Form f = new Form();
            f.id = id; f.name = name; f.label = label; f.entity = entity; f.active = active;
            f.scopeField = scopeField;
            f.fieldOrder.addAll(fieldOrder);
            return f;
        }
    }

    public static final class Nav {
        public long id;
        public String label;
        public String form;          // form name
        public int order;

        Nav copy() {
            Nav n = new Nav();
            n.id = id; n.label = label; n.form = form; n.order = order;
            return n;
        }
    }

    public final Map<String, Entity> entities = new LinkedHashMap<>();
    public final Map<String, Lookup> lookups = new LinkedHashMap<>();
    public final Map<String, Relationship> relationships = new LinkedHashMap<>();
    public final Map<String, Form> forms = new LinkedHashMap<>();
    public final List<Nav> nav = new ArrayList<>();
    public int maxSeq;

    private Catalog() {}

    // ------------------------------------------------------------------ access

    private static final Map<String, Catalog> cache = new ConcurrentHashMap<>();

    /**
     * The catalog of the connection's current (tenant) schema — cached, and
     * revalidated against the build-log sequence on every call.
     */
    public static Catalog get(Connection db) throws Exception {
        String schema = db.getSchema();
        int seq = currentSeq(db);
        Catalog cached = schema == null ? null : cache.get(schema);
        if (cached != null  &&  cached.maxSeq == seq)
            return cached;
        Catalog fresh = load(db, seq);
        if (schema != null)
            cache.put(schema, fresh);
        return fresh;
    }

    /** Drop every cached catalog (tests). */
    public static void reset() {
        cache.clear();
    }

    /** Drop one schema's cached catalog (tenant deletion). */
    public static void forget(String schema) {
        if (schema != null)
            cache.remove(schema);
    }

    private static int currentSeq(Connection db) throws Exception {
        Record r = db.fetchOne("select coalesce(max(seq), 0) n from app_build_log");
        return r.getInt("n");
    }

    // ------------------------------------------------------------------- load

    private static Catalog load(Connection db, int seq) throws Exception {
        Catalog cat = new Catalog();
        cat.maxSeq = seq;

        Map<Long, String> lookupNames = new LinkedHashMap<>();
        for (Record r : db.fetchAll("select * from app_lookup order by name")) {
            Lookup l = new Lookup();
            l.id = r.getLong("lookup_id");
            l.name = r.getString("name");
            lookupNames.put(l.id, l.name);
            cat.lookups.put(l.name, l);
        }
        for (Record r : db.fetchAll(
                "select v.*, l.name as lookup_name from app_lookup_value v "
                + "join app_lookup l on l.lookup_id = v.lookup_id "
                + "order by v.lookup_id, v.display_order")) {
            Lookup l = cat.lookups.get(r.getString("lookup_name"));
            l.values.put(r.getString("value"), r.getString("label"));
        }

        Map<Long, String> entityNames = new LinkedHashMap<>();
        for (Record r : db.fetchAll("select * from app_entity order by name")) {
            Entity e = new Entity();
            e.id = r.getLong("entity_id");
            e.name = r.getString("name");
            e.label = r.getString("label");
            e.tableName = r.getString("table_name");
            e.labelField = r.getString("label_field");
            e.active = r.getBoolean("active");
            entityNames.put(e.id, e.name);
            cat.entities.put(e.name, e);
        }
        Map<Long, Field> fieldsById = new LinkedHashMap<>();
        for (Record r : db.fetchAll(
                "select f.*, e.name as entity_name from app_field f "
                + "join app_entity e on e.entity_id = f.entity_id "
                + "order by f.entity_id, f.display_order")) {
            Field f = new Field();
            f.id = r.getLong("field_id");
            f.name = r.getString("name");
            f.label = r.getString("label");
            f.type = r.getString("type");
            f.required = r.getBoolean("required");
            f.encrypted = r.getBoolean("encrypted");
            Long lookupId = r.getLong("lookup_id");
            if (lookupId != null)
                f.lookup = lookupNames.get(lookupId);
            Long refId = r.getLong("ref_entity_id");
            if (refId != null)
                f.refEntity = entityNames.get(refId);
            f.order = r.getInt("display_order");
            f.active = r.getBoolean("active");
            fieldsById.put(f.id, f);
            cat.entities.get(r.getString("entity_name")).fields.add(f);
        }

        for (Record r : db.fetchAll("select * from app_relationship order by name")) {
            Relationship rel = new Relationship();
            rel.id = r.getLong("rel_id");
            rel.name = r.getString("name");
            rel.kind = r.getString("kind");
            rel.fromEntity = entityNames.get(r.getLong("from_entity_id"));
            rel.toEntity = entityNames.get(r.getLong("to_entity_id"));
            rel.junctionTable = r.getString("junction_table");
            rel.fromColumn = r.getString("from_column");
            rel.toColumn = r.getString("to_column");
            rel.active = r.getBoolean("active");
            cat.relationships.put(rel.name, rel);
        }

        for (Record r : db.fetchAll("select * from app_form order by name")) {
            Form f = new Form();
            f.id = r.getLong("form_id");
            f.name = r.getString("name");
            f.label = r.getString("label");
            f.entity = entityNames.get(r.getLong("entity_id"));
            f.active = r.getBoolean("active");
            Long scopeId = r.getLong("scope_field_id");
            if (scopeId != null) {
                Field scope = fieldsById.get(scopeId);
                if (scope != null)
                    f.scopeField = scope.name;
            }
            cat.forms.put(f.name, f);
        }
        for (Record r : db.fetchAll(
                "select ff.*, fo.name as form_name from app_form_field ff "
                + "join app_form fo on fo.form_id = ff.form_id "
                + "order by ff.form_id, ff.display_order")) {
            Field field = fieldsById.get(r.getLong("field_id"));
            if (field != null)
                cat.forms.get(r.getString("form_name")).fieldOrder.add(field.name);
        }

        for (Record r : db.fetchAll("select * from app_nav order by display_order, nav_id")) {
            Nav n = new Nav();
            n.id = r.getLong("nav_id");
            n.label = r.getString("label");
            n.form = entityFormName(cat, r.getLong("form_id"));
            n.order = r.getInt("display_order");
            cat.nav.add(n);
        }
        return cat;
    }

    private static String entityFormName(Catalog cat, long formId) {
        for (Form f : cat.forms.values())
            if (f.id == formId)
                return f.name;
        return null;
    }

    // ------------------------------------------------------------------- copy

    /** A deep copy for the validator to simulate a batch on. */
    public Catalog copy() {
        Catalog c = new Catalog();
        c.maxSeq = maxSeq;
        for (Map.Entry<String, Entity> e : entities.entrySet())
            c.entities.put(e.getKey(), e.getValue().copy());
        for (Map.Entry<String, Lookup> e : lookups.entrySet())
            c.lookups.put(e.getKey(), e.getValue().copy());
        for (Map.Entry<String, Relationship> e : relationships.entrySet())
            c.relationships.put(e.getKey(), e.getValue().copy());
        for (Map.Entry<String, Form> e : forms.entrySet())
            c.forms.put(e.getKey(), e.getValue().copy());
        for (Nav n : nav)
            c.nav.add(n.copy());
        return c;
    }

    // ---------------------------------------------------------------- helpers

    /** The named entity when it exists AND is active, else null. */
    public Entity activeEntity(String name) {
        Entity e = entities.get(name);
        return e != null  &&  e.active ? e : null;
    }

    /** The named form when it exists AND is active, else null. */
    public Form activeForm(String name) {
        Form f = forms.get(name);
        return f != null  &&  f.active ? f : null;
    }

    /** Whether a name is taken by any entity or relationship (both own a d_ table). */
    public boolean tableNameTaken(String name) {
        return entities.containsKey(name)  ||  relationships.containsKey(name);
    }
}
