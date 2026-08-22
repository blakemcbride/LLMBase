package com.llmbase.data;

import java.util.ArrayList;
import java.util.List;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.catalog.Catalog;
import com.llmbase.security.Permissions;
import com.llmbase.tool.ArgValidator;
import com.llmbase.tool.BusinessTool;
import com.llmbase.tool.ToolContext;
import com.llmbase.tool.ToolResult;

/**
 * Catalog-generated tools (LLMBase-Spec.md M9): every ACTIVE entity of the
 * current tenant's built application gets <code>app.&lt;entity&gt;.create</code>
 * and <code>app.&lt;entity&gt;.list</code>, wrapping {@link DynamicDataService} —
 * so conversational data entry runs through the same validated, audited tool
 * path as everything else.  Tools are derived from the catalog on demand
 * (the catalog itself is cached per schema and auto-revalidated), so they are
 * inherently per-tenant and always current.
 * <br><br>
 * The list tool returns ONLY {id, label} — record values (encrypted fields
 * above all) never ride back into the LLM context through it.
 */
public final class DynamicTools {

    private DynamicTools() {}

    /** All dynamic tools for the connection's tenant. */
    public static List<BusinessTool> all(Connection db) throws Exception {
        List<BusinessTool> out = new ArrayList<>();
        Catalog cat = Catalog.get(db);
        for (Catalog.Entity entity : cat.entities.values()) {
            if (!entity.active)
                continue;
            out.add(createTool(entity));
            out.add(listTool(entity));
        }
        return out;
    }

    /** The named dynamic tool ("app.employee.create"), or null. */
    public static BusinessTool get(Connection db, String name) throws Exception {
        if (name == null  ||  !name.startsWith("app."))
            return null;
        for (BusinessTool tool : all(db))
            if (tool.getName().equals(name))
                return tool;
        return null;
    }

    // ------------------------------------------------------------------ tools

    private static BusinessTool createTool(Catalog.Entity entity) {
        return new BusinessTool() {
            @Override
            public String getName() {
                return "app." + entity.name + ".create";
            }

            @Override
            public String getDescription() {
                return "Create one " + entity.label + " record. Arguments are the entity's "
                        + "field names; required fields must be present.";
            }

            @Override
            public JSONObject getArgumentSchema() {
                JSONObject props = new JSONObject();
                List<String> required = new ArrayList<>();
                for (Catalog.Field f : entity.fields) {
                    if (!f.active)
                        continue;
                    props.put(f.name, ArgValidator.prop("any",
                            f.label + " (" + f.type + (f.required ? ", required" : "") + ")"));
                    if (f.required)
                        required.add(f.name);
                }
                return ArgValidator.objectSchema(props, required.toArray(new String[0]));
            }

            @Override
            public String getRequiredPermission() {
                return Permissions.WRITE;
            }

            @Override
            public ToolResult execute(ToolContext ctx, JSONObject args) throws Exception {
                long id = DynamicDataService.save(ctx.getDb(), ctx.getActor(),
                        entity.name, null, args);
                JSONObject data = new JSONObject();
                data.put("id", id);
                data.put("entity", entity.name);
                data.put("label", DynamicDataService.labelOf(ctx.getDb(), entity, id));
                return ToolResult.success(data, "Created " + entity.label + " #" + id);
            }
        };
    }

    private static BusinessTool listTool(Catalog.Entity entity) {
        return new BusinessTool() {
            @Override
            public String getName() {
                return "app." + entity.name + ".list";
            }

            @Override
            public String getDescription() {
                return "List " + entity.label + " records (id and label only), optionally "
                        + "filtered by a search phrase.";
            }

            @Override
            public JSONObject getArgumentSchema() {
                JSONObject props = new JSONObject();
                props.put("search", ArgValidator.prop("string", "Optional filter phrase"));
                return ArgValidator.objectSchema(props);
            }

            @Override
            public String getRequiredPermission() {
                return Permissions.READ;
            }

            @Override
            public ToolResult execute(ToolContext ctx, JSONObject args) throws Exception {
                JSONArray rows = DynamicDataService.list(ctx.getDb(), ctx.getActor(),
                        entity.name, args.getString("search", null));
                //  Only id + label leave here: record values (encrypted fields
                //  above all) stay out of the LLM context.
                JSONArray records = new JSONArray();
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    JSONObject slim = new JSONObject();
                    long id = row.getLong("id");
                    slim.put("id", id);
                    slim.put("label", entity.labelField != null
                            &&  !row.isNull(entity.labelField)
                            ? row.getString(entity.labelField) : "#" + id);
                    records.put(slim);
                }
                JSONObject data = new JSONObject();
                data.put("entity", entity.name);
                data.put("count", records.length());
                data.put("records", records);
                return ToolResult.success(data, records.length() + " " + entity.label + " record(s)");
            }
        };
    }
}
