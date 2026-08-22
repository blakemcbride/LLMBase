package services.llmbase

import org.kissweb.json.JSONArray
import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.restServer.ProcessServlet

import com.llmbase.catalog.Catalog
import com.llmbase.catalog.CatalogJson
import com.llmbase.data.DynamicDataService
import com.llmbase.security.Actor

/**
 * The generic data endpoints over BUILT entities (LLMBase-Spec.md §6.4-6.5):
 * one service for every entity, driven by the catalog.  The M4 DynamicForm
 * screen consumes describeForm/nav; list/get/save/del/junction* carry the
 * data.  Permissions: llmbase.read to read, llmbase.write to mutate (D-M10).
 */
class AppData {

    /**
     * The shell's dynamic navigation: the catalog's nav items, in order.
     * Available to every authenticated user.
     */
    void nav(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        JSONObject catalog = CatalogJson.toJson(Catalog.get(db))
        outjson.put("nav", catalog.getJSONArray("nav"))
    }

    /**
     * One form's definition for the generic renderer: label, entity, and the
     * fields in display order (with lookup values inlined for dropdowns).
     * Required: form.
     */
    void describeForm(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        String formName = injson.getString("form")
        JSONObject catalog = CatalogJson.toJson(Catalog.get(db))
        JSONArray forms = catalog.getJSONArray("forms")
        JSONObject form = null
        for (int i = 0; i < forms.length(); i++)
            if (forms.getJSONObject(i).getString("name") == formName)
                form = forms.getJSONObject(i)
        if (form == null)
            throw new Exception("Unknown form: " + formName)
        //  Inline each lookup field's values so the renderer needs one call.
        JSONArray fields = form.getJSONArray("fields")
        JSONArray lookups = catalog.getJSONArray("lookups")
        for (int i = 0; i < fields.length(); i++) {
            JSONObject field = fields.getJSONObject(i)
            if (field.has("lookup")) {
                for (int j = 0; j < lookups.length(); j++)
                    if (lookups.getJSONObject(j).getString("name") == field.getString("lookup"))
                        field.put("values", lookups.getJSONObject(j).getJSONArray("values"))
            }
        }
        outjson.put("form", form)
        //  The relationships whose 'from' side is this form's entity (for the
        //  assignment UI).
        JSONArray rels = new JSONArray()
        JSONArray allRels = catalog.getJSONArray("relationships")
        for (int i = 0; i < allRels.length(); i++)
            if (allRels.getJSONObject(i).getString("from") == form.getString("entity"))
                rels.put(allRels.getJSONObject(i))
        outjson.put("relationships", rels)
    }

    /**
     * Rows of one entity.  Required: entity.  Optional: search; scopeField +
     * scopeValue to list only one parent's records (a scoped form's grid).
     */
    void list(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        outjson.put("rows", DynamicDataService.list(db, Actor.from(servlet),
                injson.getString("entity"), injson.getString("search", null),
                injson.getString("scopeField", null), injson.getLong("scopeValue", null)))
    }

    /**
     * One record.  Required: entity, id.
     */
    void get(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        JSONObject row = DynamicDataService.get(db, Actor.from(servlet),
                injson.getString("entity"), injson.getLong("id"))
        if (row == null)
            throw new Exception("Record not found")
        outjson.put("record", row)
    }

    /**
     * Reference choices for an entity's records: [{id, label}].  Required: entity.
     */
    void choices(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        outjson.put("choices", DynamicDataService.choices(db, Actor.from(servlet),
                injson.getString("entity")))
    }

    /**
     * Create (no id) or update (id) one record.  Required: entity, values.
     */
    void save(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        long id = DynamicDataService.save(db, Actor.from(servlet),
                injson.getString("entity"), injson.getLong("id", null),
                injson.getJSONObject("values"))
        outjson.put("id", id)
    }

    /**
     * Delete one record.  Required: entity, id.
     */
    void del(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        DynamicDataService.delete(db, Actor.from(servlet),
                injson.getString("entity"), injson.getLong("id"))
        outjson.put("ok", true)
    }

    /**
     * The records assigned through a relationship to one record.
     * Required: relationship, fromId.
     */
    void junctionList(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        outjson.put("rows", DynamicDataService.junctionList(db, Actor.from(servlet),
                injson.getString("relationship"), injson.getLong("fromId")))
    }

    /**
     * Replace one record's assignments.  Required: relationship, fromId, toIds[].
     */
    void junctionSet(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        JSONArray ids = injson.getJSONArray("toIds")
        List<Long> toIds = []
        for (int i = 0; i < ids.length(); i++)
            toIds.add(ids.getLong(i))
        DynamicDataService.junctionSet(db, Actor.from(servlet),
                injson.getString("relationship"), injson.getLong("fromId"), toIds)
        outjson.put("ok", true)
    }
}
