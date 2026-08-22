package com.llmbase.builder;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.Config;
import com.llmbase.catalog.Catalog;

/**
 * Deterministic validation of a build-op batch against the catalog
 * (LLMBase-Spec.md §6.3).  Walks the ops IN ORDER, simulating each op's effect
 * on a {@link Catalog#copy()} so later ops in the same batch see earlier ones
 * (define_entity employee → add_field employee ssn is one valid batch).  Every
 * problem in the whole batch is collected and reported together.
 * <br><br>
 * Validation also NORMALIZES the ops in place: names are sanitized to
 * canonical snake_case, defaulted values (labels, label_field, kind, field
 * labels) are filled in.  The engine then applies the normalized ops verbatim,
 * and the build log stores them — so replay re-executes exactly what was
 * applied, immune to future changes in defaulting rules.
 */
public final class OpValidator {

    /** The op vocabulary (v1). */
    public static final Set<String> OPS = Set.of(
            "define_entity", "add_field", "alter_field", "rename_field",
            "remove_field", "drop_field_data", "define_lookup",
            "define_relationship", "remove_relationship", "drop_relationship_data",
            "define_form", "reorder_form_fields", "set_form_scope", "add_nav_item",
            "remove_nav_item", "rename_entity", "alter_entity", "remove_entity",
            "drop_entity_data");

    private OpValidator() {}

    /**
     * Validate (and normalize) a batch against the given catalog copy, which is
     * mutated to simulate each op's effect.  Throws with EVERY problem found;
     * an op that failed does not apply its effect (later ops may then cascade
     * errors — all are reported).
     */
    public static void validate(Catalog cat, JSONArray ops) throws BuildException {
        List<String> problems = new ArrayList<>();
        if (ops == null  ||  ops.length() == 0)
            throw new BuildException("the instruction contains no operations");
        for (int i = 0; i < ops.length(); i++) {
            Object element = ops.get(i);
            if (!(element instanceof JSONObject)) {
                problems.add(where(i, "?") + "each operation must be a JSON object");
                continue;
            }
            JSONObject op = (JSONObject) element;
            String kind = op.getString("op", null);
            if (kind == null  ||  !OPS.contains(kind)) {
                problems.add(where(i, kind == null ? "?" : kind) + "unknown operation"
                        + (kind == null ? " (missing 'op')" : " '" + kind + "'"));
                continue;
            }
            List<String> opProblems = new ArrayList<>();
            try {
                validateOne(cat, op, kind, opProblems);
            } catch (Exception e) {
                opProblems.add(e.getMessage());
            }
            for (String p : opProblems)
                problems.add(where(i, kind) + p);
        }
        if (!problems.isEmpty())
            throw new BuildException(problems);
    }

    private static String where(int index, String kind) {
        return "op " + (index + 1) + " (" + kind + "): ";
    }

    // -------------------------------------------------------------- dispatch

    private static void validateOne(Catalog cat, JSONObject op, String kind, List<String> problems) {
        switch (kind) {
            case "define_entity":         defineEntity(cat, op, problems); break;
            case "add_field":             addField(cat, op, problems); break;
            case "alter_field":           alterField(cat, op, problems); break;
            case "rename_field":          renameField(cat, op, problems); break;
            case "remove_field":          removeField(cat, op, problems); break;
            case "drop_field_data":       dropFieldData(cat, op, problems); break;
            case "define_lookup":         defineLookup(cat, op, problems); break;
            case "define_relationship":   defineRelationship(cat, op, problems); break;
            case "remove_relationship":   removeRelationship(cat, op, problems); break;
            case "drop_relationship_data": dropRelationshipData(cat, op, problems); break;
            case "define_form":           defineForm(cat, op, problems); break;
            case "reorder_form_fields":   reorderFormFields(cat, op, problems); break;
            case "set_form_scope":        setFormScope(cat, op, problems); break;
            case "add_nav_item":          addNavItem(cat, op, problems); break;
            case "remove_nav_item":       removeNavItem(cat, op, problems); break;
            case "rename_entity":         renameEntity(cat, op, problems); break;
            case "alter_entity":          alterEntity(cat, op, problems); break;
            case "remove_entity":         removeEntity(cat, op, problems); break;
            case "drop_entity_data":      dropEntityData(cat, op, problems); break;
            default:
                problems.add("unhandled operation");
        }
    }

    // ------------------------------------------------------------------- ops

    private static void defineEntity(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "name", false, problems);
        if (name == null)
            return;
        if (cat.tableNameTaken(name)) {
            problems.add("an entity or relationship named '" + name + "' already exists");
            return;
        }
        defaultLabel(op, name);

        Catalog.Entity entity = new Catalog.Entity();
        entity.name = name;
        entity.label = op.getString("label");
        entity.tableName = "d_" + name;
        entity.active = true;

        JSONArray fields = op.getJSONArray("fields", true);
        op.put("fields", fields);
        int order = 0;
        for (int i = 0; i < fields.length(); i++) {
            if (!(fields.get(i) instanceof JSONObject)) {
                problems.add("field " + (i + 1) + " must be a JSON object");
                continue;
            }
            JSONObject fieldSpec = fields.getJSONObject(i);
            Catalog.Field f = checkFieldSpec(cat, entity, fieldSpec, problems);
            if (f != null) {
                f.order = ++order;
                entity.fields.add(f);
            }
        }

        //  The label field: explicit, or the first required plain-text field,
        //  else the first plain-text field, else none.  Encrypted fields can
        //  never label a record (their values are unreadable in lists).
        String labelField = op.getString("label_field", null);
        if (labelField != null) {
            labelField = Identifiers.sanitize(labelField);
            Catalog.Field f = entity.field(labelField);
            if (f == null)
                problems.add("label_field '" + labelField + "' is not a field of the entity");
            else if (!"text".equals(f.type)  ||  f.encrypted)
                problems.add("label_field '" + labelField + "' must be an unencrypted text field");
        } else {
            for (Catalog.Field f : entity.fields)
                if ("text".equals(f.type)  &&  !f.encrypted  &&  f.required) {
                    labelField = f.name;
                    break;
                }
            if (labelField == null)
                for (Catalog.Field f : entity.fields)
                    if ("text".equals(f.type)  &&  !f.encrypted) {
                        labelField = f.name;
                        break;
                    }
        }
        entity.labelField = labelField;
        if (labelField == null)
            op.remove("label_field");
        else
            op.put("label_field", labelField);

        if (problems.isEmpty())
            cat.entities.put(name, entity);
    }

    private static void addField(Catalog cat, JSONObject op, List<String> problems) {
        Catalog.Entity entity = requireEntity(cat, op, problems);
        JSONObject fieldSpec = op.getJSONObject("field");
        if (fieldSpec == null) {
            problems.add("missing 'field'");
            return;
        }
        if (entity == null)
            return;
        Catalog.Field f = checkFieldSpec(cat, entity, fieldSpec, problems);
        if (f == null  ||  !problems.isEmpty())
            return;
        f.order = maxFieldOrder(entity) + 1;
        entity.fields.add(f);
        //  The new field joins every form of the entity (at the end), so a form
        //  built before the field still shows it.
        for (Catalog.Form form : cat.forms.values())
            if (form.entity.equals(entity.name))
                form.fieldOrder.add(f.name);
    }

    private static void alterField(Catalog cat, JSONObject op, List<String> problems) {
        Catalog.Field f = requireField(cat, op, problems);
        JSONObject set = op.getJSONObject("set");
        if (set == null  ||  set.length() == 0) {
            problems.add("missing 'set' (allowed: label, required, encrypted)");
            return;
        }
        for (String key : set.keySet())
            if (!"label".equals(key)  &&  !"required".equals(key)  &&  !"encrypted".equals(key))
                problems.add("'set." + key + "' is not alterable (allowed: label, required, encrypted)");
        if (f == null  ||  !problems.isEmpty())
            return;
        if (set.has("label")) {
            String label = set.getString("label", "").trim();
            if (label.isEmpty()) {
                problems.add("label cannot be empty");
                return;
            }
            f.label = label;
        }
        if (set.has("required"))
            f.required = set.getBoolean("required");
        if (set.has("encrypted")) {
            boolean encrypted = set.getBoolean("encrypted");
            if (!encrypted  &&  f.encrypted) {
                problems.add("decrypting a field in place is not supported (LLMBase-Spec.md D-M8)");
                return;
            }
            if (encrypted  &&  !f.encrypted) {
                if (!"text".equals(f.type)) {
                    problems.add("only text fields can be encrypted");
                    return;
                }
                if (encryptionKeyMissing()) {
                    problems.add("LlmBaseEncryptionKey is not configured in application.ini");
                    return;
                }
                Catalog.Entity entity = cat.entities.get(op.getString("entity"));
                if (entity != null  &&  f.name.equals(entity.labelField)) {
                    problems.add("'" + f.name + "' is the entity's label field and cannot be encrypted");
                    return;
                }
                f.encrypted = true;
            }
        }
    }

    private static void renameField(Catalog cat, JSONObject op, List<String> problems) {
        Catalog.Entity entity = requireEntity(cat, op, problems);
        String from = canonicalName(op, "from", true, problems);
        String to = canonicalName(op, "to", true, problems);
        if (entity == null  ||  from == null  ||  to == null)
            return;
        Catalog.Field f = entity.field(from);
        if (f == null  ||  !f.active) {
            problems.add("entity '" + entity.name + "' has no active field '" + from + "'");
            return;
        }
        if (entity.field(to) != null) {
            problems.add("entity '" + entity.name + "' already has a field '" + to + "'");
            return;
        }
        f.name = to;
        if (from.equals(entity.labelField))
            entity.labelField = to;
        for (Catalog.Form form : cat.forms.values())
            if (form.entity.equals(entity.name))
                form.fieldOrder.replaceAll(n -> n.equals(from) ? to : n);
    }

    private static void removeField(Catalog cat, JSONObject op, List<String> problems) {
        Catalog.Entity entity = requireEntity(cat, op, problems);
        Catalog.Field f = requireField(cat, op, problems);
        if (entity == null  ||  f == null  ||  !problems.isEmpty())
            return;
        f.active = false;
        if (f.name.equals(entity.labelField))
            entity.labelField = null;
    }

    private static void dropFieldData(Catalog cat, JSONObject op, List<String> problems) {
        Catalog.Entity entity = anyEntity(cat, op, problems);
        String name = canonicalName(op, "field", true, problems);
        if (entity == null  ||  name == null)
            return;
        Catalog.Field f = entity.field(name);
        if (f == null) {
            problems.add("entity '" + entity.name + "' has no field '" + name + "'");
            return;
        }
        entity.fields.remove(f);
        if (name.equals(entity.labelField))
            entity.labelField = null;
        for (Catalog.Form form : cat.forms.values())
            if (form.entity.equals(entity.name))
                form.fieldOrder.remove(name);
    }

    private static void defineLookup(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "name", false, problems);
        if (name == null)
            return;
        if (cat.lookups.containsKey(name)) {
            problems.add("a lookup named '" + name + "' already exists");
            return;
        }
        JSONArray values = op.getJSONArray("values", true);
        if (values.length() == 0) {
            problems.add("a lookup needs at least one value");
            return;
        }
        Catalog.Lookup lookup = new Catalog.Lookup();
        lookup.name = name;
        for (int i = 0; i < values.length(); i++) {
            if (!(values.get(i) instanceof JSONObject)) {
                problems.add("value " + (i + 1) + " must be a JSON object {value, label}");
                continue;
            }
            JSONObject v = values.getJSONObject(i);
            String value = v.getString("value", "").trim();
            if (value.isEmpty()  ||  value.length() > 120) {
                problems.add("value " + (i + 1) + " must be 1-120 characters");
                continue;
            }
            if (lookup.values.containsKey(value)) {
                problems.add("duplicate value '" + value + "'");
                continue;
            }
            String label = v.getString("label", "").trim();
            if (label.isEmpty())
                label = value;
            v.put("label", label);
            lookup.values.put(value, label);
        }
        if (problems.isEmpty())
            cat.lookups.put(name, lookup);
    }

    private static void defineRelationship(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "name", false, problems);
        String kind = op.getString("kind", "many_to_many");
        op.put("kind", kind);
        if (!"many_to_many".equals(kind))
            problems.add("kind must be many_to_many (a many-to-one is a reference field)");
        Catalog.Entity from = requireNamedEntity(cat, op, "from", problems);
        Catalog.Entity to = requireNamedEntity(cat, op, "to", problems);
        if (name == null  ||  from == null  ||  to == null  ||  !problems.isEmpty())
            return;
        if (cat.tableNameTaken(name)) {
            problems.add("an entity or relationship named '" + name + "' already exists");
            return;
        }
        Catalog.Relationship rel = new Catalog.Relationship();
        rel.name = name;
        rel.kind = kind;
        rel.fromEntity = from.name;
        rel.toEntity = to.name;
        rel.junctionTable = "d_" + name;
        rel.fromColumn = from.name + "_id";
        rel.toColumn = to.name.equals(from.name) ? to.name + "_id_2" : to.name + "_id";
        rel.active = true;
        //  Columns are fixed at creation; the engine reads them from the op.
        op.put("junction_table", rel.junctionTable);
        op.put("from_column", rel.fromColumn);
        op.put("to_column", rel.toColumn);
        cat.relationships.put(name, rel);
    }

    private static void removeRelationship(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "name", false, problems);
        if (name == null)
            return;
        Catalog.Relationship rel = cat.relationships.get(name);
        if (rel == null  ||  !rel.active) {
            problems.add("no active relationship '" + name + "'");
            return;
        }
        rel.active = false;
    }

    private static void dropRelationshipData(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "name", false, problems);
        if (name == null)
            return;
        if (cat.relationships.remove(name) == null)
            problems.add("no relationship '" + name + "'");
    }

    private static void defineForm(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "name", false, problems);
        Catalog.Entity entity = requireEntity(cat, op, problems);
        if (name == null  ||  entity == null)
            return;
        if (cat.forms.containsKey(name)) {
            problems.add("a form named '" + name + "' already exists");
            return;
        }
        Catalog.Form form = new Catalog.Form();
        form.name = name;
        form.entity = entity.name;
        form.active = true;
        defaultLabel(op, name);
        form.label = op.getString("label");

        if (op.has("fields")) {
            JSONArray fields = op.getJSONArray("fields");
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < fields.length(); i++) {
                //  Field entries are names; an LLM sometimes sends {name: ...}
                //  objects instead — accept both, normalize to the string form.
                Object element = fields.get(i);
                String raw = element instanceof JSONObject
                        ? ((JSONObject) element).getString("name", "")
                        : String.valueOf(element);
                String fieldName = Identifiers.sanitize(raw);
                fields.put(i, fieldName);
                Catalog.Field f = entity.field(fieldName);
                if (f == null  ||  !f.active)
                    problems.add("'" + fieldName + "' is not an active field of '" + entity.name + "'");
                else if (!seen.add(fieldName))
                    problems.add("field '" + fieldName + "' is listed twice");
                else
                    form.fieldOrder.add(fieldName);
            }
        } else {
            for (Catalog.Field f : entity.fields)
                if (f.active)
                    form.fieldOrder.add(f.name);
        }
        //  Optional master selector, given at definition time.
        if (op.has("scope_field")  &&  !op.isNull("scope_field")) {
            String scope = scopeFieldName(op, entity, problems);
            if (scope != null)
                form.scopeField = scope;
        }
        if (problems.isEmpty())
            cat.forms.put(name, form);
    }

    /**
     * <code>set_form_scope</code>: make one of the form entity's reference fields the
     * screen's master selector — or clear it when no field is named.
     */
    private static void setFormScope(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "form", false, problems);
        if (name == null)
            return;
        Catalog.Form form = cat.activeForm(name);
        if (form == null) {
            problems.add("no active form '" + name + "'");
            return;
        }
        String raw = op.getString("field", null);
        if (raw == null  ||  raw.trim().isEmpty()) {
            op.put("field", "");           // normalized: clear the scope
            form.scopeField = null;
            return;
        }
        Catalog.Entity entity = cat.activeEntity(form.entity);
        if (entity == null) {
            problems.add("form '" + name + "' has no active entity");
            return;
        }
        String scope = scopeFieldName(op, entity, problems);
        if (scope != null)
            form.scopeField = scope;
    }

    /**
     * Validate and normalize a scope-field attribute against the form's entity: it must
     * name an active <code>reference</code> field, since the selector picks a parent
     * record.  Reads <code>field</code> when present, else <code>scope_field</code>.
     *
     * @return the canonical field name, or null when the attribute is unusable
     */
    private static String scopeFieldName(JSONObject op, Catalog.Entity entity, List<String> problems) {
        String attribute = op.has("field") ? "field" : "scope_field";
        String fieldName = canonicalName(op, attribute, true, problems);
        if (fieldName == null)
            return null;
        Catalog.Field f = entity.field(fieldName);
        if (f == null  ||  !f.active) {
            problems.add("entity '" + entity.name + "' has no active field '" + fieldName + "'");
            return null;
        }
        if (!"reference".equals(f.type)) {
            problems.add("the screen selector must be a reference field (a link to another "
                    + "record type); '" + fieldName + "' is of type " + f.type);
            return null;
        }
        return fieldName;
    }

    private static void reorderFormFields(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "form", false, problems);
        if (name == null)
            return;
        Catalog.Form form = cat.activeForm(name);
        if (form == null) {
            problems.add("no active form '" + name + "'");
            return;
        }
        Catalog.Entity entity = cat.entities.get(form.entity);
        JSONArray order = op.getJSONArray("order", true);
        //  The given order must be a permutation of the form's ACTIVE fields.
        Set<String> expected = new HashSet<>();
        for (String fieldName : form.fieldOrder) {
            Catalog.Field f = entity == null ? null : entity.field(fieldName);
            if (f != null  &&  f.active)
                expected.add(fieldName);
        }
        List<String> given = new ArrayList<>();
        for (int i = 0; i < order.length(); i++) {
            Object element = order.get(i);
            String raw = element instanceof JSONObject
                    ? ((JSONObject) element).getString("name", "")
                    : String.valueOf(element);
            String fieldName = Identifiers.sanitize(raw);
            order.put(i, fieldName);
            given.add(fieldName);
        }
        if (new HashSet<>(given).size() != given.size()) {
            problems.add("the order lists a field twice");
            return;
        }
        if (!new HashSet<>(given).equals(expected)) {
            problems.add("the order must contain exactly the form's active fields: "
                    + String.join(", ", new java.util.TreeSet<>(expected)));
            return;
        }
        //  Reorder: the given active fields first, inactive rows keep their
        //  relative order at the end.
        List<String> inactive = new ArrayList<>(form.fieldOrder);
        inactive.removeAll(given);
        form.fieldOrder.clear();
        form.fieldOrder.addAll(given);
        form.fieldOrder.addAll(inactive);
    }

    private static void addNavItem(Catalog cat, JSONObject op, List<String> problems) {
        String formName = canonicalName(op, "form", false, problems);
        if (formName == null)
            return;
        Catalog.Form form = cat.activeForm(formName);
        if (form == null) {
            problems.add("no active form '" + formName + "'");
            return;
        }
        for (Catalog.Nav n : cat.nav)
            if (n.form.equals(formName)) {
                problems.add("form '" + formName + "' is already on the navigation");
                return;
            }
        String label = op.getString("label", "").trim();
        if (label.isEmpty())
            label = form.label;
        op.put("label", label);
        Catalog.Nav nav = new Catalog.Nav();
        nav.label = label;
        nav.form = formName;
        nav.order = cat.nav.size() + 1;
        cat.nav.add(nav);
    }

    private static void removeNavItem(Catalog cat, JSONObject op, List<String> problems) {
        String formName = canonicalName(op, "form", false, problems);
        if (formName == null)
            return;
        for (Catalog.Nav n : cat.nav)
            if (n.form.equals(formName)) {
                cat.nav.remove(n);
                return;
            }
        problems.add("form '" + formName + "' is not on the navigation");
    }

    private static void renameEntity(Catalog cat, JSONObject op, List<String> problems) {
        String from = canonicalName(op, "from", false, problems);
        String to = canonicalName(op, "to", false, problems);
        if (from == null  ||  to == null)
            return;
        Catalog.Entity entity = cat.activeEntity(from);
        if (entity == null) {
            problems.add("no active entity '" + from + "'");
            return;
        }
        if (cat.tableNameTaken(to)) {
            problems.add("an entity or relationship named '" + to + "' already exists");
            return;
        }
        cat.entities.remove(from);
        entity.name = to;
        entity.tableName = "d_" + to;
        cat.entities.put(to, entity);
        for (Catalog.Entity other : cat.entities.values())
            for (Catalog.Field f : other.fields)
                if (from.equals(f.refEntity))
                    f.refEntity = to;
        for (Catalog.Relationship rel : cat.relationships.values()) {
            if (from.equals(rel.fromEntity))
                rel.fromEntity = to;
            if (from.equals(rel.toEntity))
                rel.toEntity = to;
        }
        for (Catalog.Form form : cat.forms.values())
            if (from.equals(form.entity))
                form.entity = to;
    }

    private static void alterEntity(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "name", false, problems);
        if (name == null)
            return;
        Catalog.Entity entity = cat.activeEntity(name);
        if (entity == null) {
            problems.add("no active entity '" + name + "'");
            return;
        }
        JSONObject set = op.getJSONObject("set");
        if (set == null  ||  set.length() == 0) {
            problems.add("missing 'set' (allowed: label, label_field)");
            return;
        }
        for (String key : set.keySet())
            if (!"label".equals(key)  &&  !"label_field".equals(key))
                problems.add("'set." + key + "' is not alterable (allowed: label, label_field)");
        if (!problems.isEmpty())
            return;
        if (set.has("label")) {
            String label = set.getString("label", "").trim();
            if (label.isEmpty()) {
                problems.add("label cannot be empty");
                return;
            }
            entity.label = label;
        }
        if (set.has("label_field")) {
            String labelField = Identifiers.sanitize(set.getString("label_field", ""));
            set.put("label_field", labelField);
            Catalog.Field f = entity.field(labelField);
            if (f == null  ||  !f.active) {
                problems.add("'" + labelField + "' is not an active field of '" + name + "'");
                return;
            }
            if (!"text".equals(f.type)  ||  f.encrypted) {
                problems.add("the label field must be an unencrypted text field");
                return;
            }
            entity.labelField = labelField;
        }
    }

    private static void removeEntity(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "name", false, problems);
        if (name == null)
            return;
        Catalog.Entity entity = cat.activeEntity(name);
        if (entity == null) {
            problems.add("no active entity '" + name + "'");
            return;
        }
        for (Catalog.Entity other : cat.entities.values()) {
            if (other == entity  ||  !other.active)
                continue;
            for (Catalog.Field f : other.fields)
                if (f.active  &&  name.equals(f.refEntity)) {
                    problems.add("'" + other.name + "." + f.name + "' references it — remove that field first");
                    return;
                }
        }
        for (Catalog.Relationship rel : cat.relationships.values())
            if (rel.active  &&  (name.equals(rel.fromEntity)  ||  name.equals(rel.toEntity))) {
                problems.add("relationship '" + rel.name + "' involves it — remove the relationship first");
                return;
            }
        entity.active = false;
        for (Catalog.Form form : cat.forms.values())
            if (name.equals(form.entity)  &&  form.active) {
                form.active = false;
                cat.nav.removeIf(n -> n.form.equals(form.name));
            }
    }

    private static void dropEntityData(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "name", false, problems);
        if (name == null)
            return;
        Catalog.Entity entity = cat.entities.get(name);
        if (entity == null) {
            problems.add("no entity '" + name + "'");
            return;
        }
        //  Physical drop needs every physical dependency gone: reference COLUMNS
        //  (even soft-removed ones still exist physically) and junction tables.
        for (Catalog.Entity other : cat.entities.values()) {
            if (other == entity)
                continue;
            for (Catalog.Field f : other.fields)
                if (name.equals(f.refEntity)) {
                    problems.add("'" + other.name + "." + f.name + "' still references it physically — drop_field_data first");
                    return;
                }
        }
        for (Catalog.Relationship rel : cat.relationships.values())
            if (name.equals(rel.fromEntity)  ||  name.equals(rel.toEntity)) {
                problems.add("relationship '" + rel.name + "' still exists physically — drop_relationship_data first");
                return;
            }
        cat.entities.remove(name);
        List<String> deadForms = new ArrayList<>();
        for (Catalog.Form form : cat.forms.values())
            if (name.equals(form.entity))
                deadForms.add(form.name);
        for (String formName : deadForms) {
            cat.forms.remove(formName);
            cat.nav.removeIf(n -> n.form.equals(formName));
        }
    }

    // -------------------------------------------------------------- field spec

    /**
     * Validate one field specification ({name, type, required?, encrypted?,
     * label?, lookup?, entity?}), normalizing it in place.  Returns the model
     * field, or null when invalid.
     */
    private static Catalog.Field checkFieldSpec(Catalog cat, Catalog.Entity entity,
                                                JSONObject spec, List<String> problems) {
        int before = problems.size();
        String name = canonicalName(spec, "name", true, problems);
        if (name != null  &&  entity.field(name) != null)
            problems.add("entity '" + entity.name + "' already has a field '" + name + "'"
                    + (entity.field(name).active ? "" : " (soft-removed; drop_field_data first)"));
        String type = spec.getString("type", null);
        if (!TypeSystem.isValid(type)) {
            problems.add("field '" + name + "': unknown type '" + type + "' (one of: "
                    + String.join(", ", new java.util.TreeSet<>(TypeSystem.TYPES)) + ")");
            return null;
        }
        Catalog.Field f = new Catalog.Field();
        f.name = name;
        f.type = type;
        f.required = spec.getBoolean("required", false);
        f.encrypted = spec.getBoolean("encrypted", false);
        f.active = true;
        String label = spec.getString("label", "").trim();
        if (label.isEmpty()  &&  name != null)
            label = Identifiers.labelFrom(name);
        f.label = label;
        spec.put("label", label);

        if (f.encrypted) {
            if (!"text".equals(type))
                problems.add("field '" + name + "': only text fields can be encrypted");
            if (encryptionKeyMissing())
                problems.add("field '" + name + "': LlmBaseEncryptionKey is not configured in application.ini");
        }
        if ("lookup".equals(type)) {
            String lookupName = Identifiers.sanitize(spec.getString("lookup", ""));
            spec.put("lookup", lookupName);
            if (!cat.lookups.containsKey(lookupName))
                problems.add("field '" + name + "': no lookup '" + lookupName + "'");
            f.lookup = lookupName;
        } else if (spec.has("lookup"))
            problems.add("field '" + name + "': 'lookup' only applies to type lookup");
        if ("reference".equals(type)) {
            String refName = Identifiers.sanitize(spec.getString("entity", ""));
            spec.put("entity", refName);
            if (cat.activeEntity(refName) == null)
                problems.add("field '" + name + "': no active entity '" + refName + "' to reference");
            f.refEntity = refName;
        } else if (spec.has("entity"))
            problems.add("field '" + name + "': 'entity' only applies to type reference");

        return problems.size() == before ? f : null;
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Sanitize the named attribute in place; report and return null when it is
     * missing or invalid.
     */
    private static String canonicalName(JSONObject op, String attribute, boolean isColumn,
                                        List<String> problems) {
        String raw = op.getString(attribute, null);
        if (raw == null  ||  raw.trim().isEmpty()) {
            problems.add("missing '" + attribute + "'");
            return null;
        }
        String name = Identifiers.sanitize(raw);
        String bad = Identifiers.check(name, isColumn);
        if (bad != null) {
            problems.add(attribute + ": " + bad);
            return null;
        }
        op.put(attribute, name);
        return name;
    }

    private static void defaultLabel(JSONObject op, String name) {
        String label = op.getString("label", "").trim();
        if (label.isEmpty())
            label = Identifiers.labelFrom(name);
        op.put("label", label);
    }

    private static Catalog.Entity requireEntity(Catalog cat, JSONObject op, List<String> problems) {
        return requireNamedEntity(cat, op, "entity", problems);
    }

    private static Catalog.Entity requireNamedEntity(Catalog cat, JSONObject op, String attribute,
                                                     List<String> problems) {
        String name = canonicalName(op, attribute, false, problems);
        if (name == null)
            return null;
        Catalog.Entity entity = cat.activeEntity(name);
        if (entity == null)
            problems.add("no active entity '" + name + "'");
        return entity;
    }

    /** The entity whether active or not (physical-drop ops). */
    private static Catalog.Entity anyEntity(Catalog cat, JSONObject op, List<String> problems) {
        String name = canonicalName(op, "entity", false, problems);
        if (name == null)
            return null;
        Catalog.Entity entity = cat.entities.get(name);
        if (entity == null)
            problems.add("no entity '" + name + "'");
        return entity;
    }

    /** The op's active field on its active entity ('entity' + 'field'). */
    private static Catalog.Field requireField(Catalog cat, JSONObject op, List<String> problems) {
        Catalog.Entity entity = requireEntity(cat, op, problems);
        String name = canonicalName(op, "field", true, problems);
        if (entity == null  ||  name == null)
            return null;
        Catalog.Field f = entity.field(name);
        if (f == null  ||  !f.active) {
            problems.add("entity '" + entity.name + "' has no active field '" + name + "'");
            return null;
        }
        return f;
    }

    private static int maxFieldOrder(Catalog.Entity entity) {
        int max = 0;
        for (Catalog.Field f : entity.fields)
            if (f.order > max)
                max = f.order;
        return max;
    }

    private static boolean encryptionKeyMissing() {
        return Config.get().getEncryptionKey().isEmpty();
    }
}
