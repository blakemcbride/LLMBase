package com.llmbase.catalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

/**
 * Renders the catalog for its consumers: a canonical, deterministic STRING for
 * replay-equality assertions and change detection (JSON key order is not
 * guaranteed, so equality comparisons never use JSON), and a JSON form for the
 * frontend and (from M5) the LLM's context.
 */
public final class CatalogJson {

    private CatalogJson() {}

    // ------------------------------------------------------- canonical string

    /**
     * The whole catalog as one canonical string: same catalog, same string —
     * regardless of load order, ids, or JSON implementation.  Elements are
     * sorted by name; fields and form fields keep their display order (order is
     * part of the definition).  Ids are deliberately excluded: two tenants
     * built by the same script are identical by THIS measure even though their
     * generated ids differ.
     */
    public static String describe(Catalog cat) {
        StringBuilder sb = new StringBuilder();
        List<String> names = new ArrayList<>(cat.lookups.keySet());
        java.util.Collections.sort(names);
        for (String name : names) {
            Catalog.Lookup l = cat.lookups.get(name);
            sb.append("lookup ").append(l.name).append(" {");
            boolean first = true;
            for (Map.Entry<String, String> v : l.values.entrySet()) {
                if (!first)
                    sb.append(", ");
                first = false;
                sb.append(v.getKey()).append('=').append(v.getValue());
            }
            sb.append("}\n");
        }

        names = new ArrayList<>(cat.entities.keySet());
        java.util.Collections.sort(names);
        for (String name : names) {
            Catalog.Entity e = cat.entities.get(name);
            sb.append("entity ").append(e.name)
                    .append(" label='").append(e.label).append('\'')
                    .append(" table=").append(e.tableName)
                    .append(" labelField=").append(e.labelField)
                    .append(e.active ? "" : " INACTIVE")
                    .append(" {\n");
            for (Catalog.Field f : e.fields) {
                sb.append("  ").append(f.name)
                        .append(' ').append(f.type)
                        .append(" label='").append(f.label).append('\'');
                if (f.required)
                    sb.append(" required");
                if (f.encrypted)
                    sb.append(" encrypted");
                if (f.lookup != null)
                    sb.append(" lookup=").append(f.lookup);
                if (f.refEntity != null)
                    sb.append(" ref=").append(f.refEntity);
                if (!f.active)
                    sb.append(" INACTIVE");
                sb.append('\n');
            }
            sb.append("}\n");
        }

        names = new ArrayList<>(cat.relationships.keySet());
        java.util.Collections.sort(names);
        for (String name : names) {
            Catalog.Relationship r = cat.relationships.get(name);
            sb.append("relationship ").append(r.name)
                    .append(' ').append(r.kind)
                    .append(' ').append(r.fromEntity).append(" -> ").append(r.toEntity)
                    .append(" junction=").append(r.junctionTable)
                    .append(" cols=").append(r.fromColumn).append(',').append(r.toColumn)
                    .append(r.active ? "" : " INACTIVE")
                    .append('\n');
        }

        names = new ArrayList<>(cat.forms.keySet());
        java.util.Collections.sort(names);
        for (String name : names) {
            Catalog.Form f = cat.forms.get(name);
            sb.append("form ").append(f.name)
                    .append(" label='").append(f.label).append('\'')
                    .append(" entity=").append(f.entity);
            if (f.scopeField != null)
                sb.append(" scope=").append(f.scopeField);
            sb.append(f.active ? "" : " INACTIVE")
                    .append(" fields=[").append(String.join(", ", f.fieldOrder)).append("]\n");
        }

        for (Catalog.Nav n : cat.nav)
            sb.append("nav '").append(n.label).append("' -> ").append(n.form).append('\n');
        return sb.toString();
    }

    // ------------------------------------------------------------------- JSON

    /**
     * The active catalog as JSON for the frontend (forms/nav) and the LLM
     * context (M5): only ACTIVE elements, fields in display order.
     */
    public static JSONObject toJson(Catalog cat) {
        JSONObject out = new JSONObject();

        JSONArray entities = new JSONArray();
        for (Catalog.Entity e : cat.entities.values()) {
            if (!e.active)
                continue;
            JSONObject je = new JSONObject();
            je.put("name", e.name);
            je.put("label", e.label);
            if (e.labelField != null)
                je.put("labelField", e.labelField);
            JSONArray fields = new JSONArray();
            for (Catalog.Field f : e.fields) {
                if (!f.active)
                    continue;
                fields.put(fieldJson(f));
            }
            je.put("fields", fields);
            entities.put(je);
        }
        out.put("entities", entities);

        JSONArray lookups = new JSONArray();
        for (Catalog.Lookup l : cat.lookups.values()) {
            JSONObject jl = new JSONObject();
            jl.put("name", l.name);
            JSONArray values = new JSONArray();
            for (Map.Entry<String, String> v : l.values.entrySet()) {
                JSONObject jv = new JSONObject();
                jv.put("value", v.getKey());
                jv.put("label", v.getValue());
                values.put(jv);
            }
            jl.put("values", values);
            lookups.put(jl);
        }
        out.put("lookups", lookups);

        JSONArray rels = new JSONArray();
        for (Catalog.Relationship r : cat.relationships.values()) {
            if (!r.active)
                continue;
            JSONObject jr = new JSONObject();
            jr.put("name", r.name);
            jr.put("kind", r.kind);
            jr.put("from", r.fromEntity);
            jr.put("to", r.toEntity);
            rels.put(jr);
        }
        out.put("relationships", rels);

        JSONArray forms = new JSONArray();
        for (Catalog.Form f : cat.forms.values()) {
            if (!f.active)
                continue;
            Catalog.Entity e = cat.entities.get(f.entity);
            JSONObject jf = new JSONObject();
            jf.put("name", f.name);
            jf.put("label", f.label);
            jf.put("entity", f.entity);
            //  The master selector, described in full: it drives the screen but is
            //  not necessarily one of the form's listed fields.
            Catalog.Field scope = f.scopeField == null || e == null ? null : e.field(f.scopeField);
            if (scope != null  &&  scope.active) {
                JSONObject js = fieldJson(scope);
                jf.put("scope", js);
                jf.put("scopeField", scope.name);
            }
            JSONArray fields = new JSONArray();
            for (String fieldName : f.fieldOrder) {
                Catalog.Field field = e == null ? null : e.field(fieldName);
                if (field == null  ||  !field.active)
                    continue;
                fields.put(fieldJson(field));
            }
            jf.put("fields", fields);
            forms.put(jf);
        }
        out.put("forms", forms);

        JSONArray nav = new JSONArray();
        for (Catalog.Nav n : cat.nav) {
            Catalog.Form f = cat.forms.get(n.form);
            if (f == null  ||  !f.active)
                continue;
            JSONObject jn = new JSONObject();
            jn.put("label", n.label);
            jn.put("form", n.form);
            nav.put(jn);
        }
        out.put("nav", nav);
        return out;
    }

    private static JSONObject fieldJson(Catalog.Field f) {
        JSONObject jf = new JSONObject();
        jf.put("name", f.name);
        jf.put("label", f.label);
        jf.put("type", f.type);
        if (f.required)
            jf.put("required", true);
        if (f.encrypted)
            jf.put("encrypted", true);
        if (f.lookup != null)
            jf.put("lookup", f.lookup);
        if (f.refEntity != null)
            jf.put("refEntity", f.refEntity);
        return jf;
    }
}
