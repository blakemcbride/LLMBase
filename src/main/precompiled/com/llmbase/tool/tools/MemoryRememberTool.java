package com.llmbase.tool.tools;

import org.kissweb.json.JSONObject;

import com.llmbase.memory.MemoryService;
import com.llmbase.security.Permissions;
import com.llmbase.tool.ArgValidator;
import com.llmbase.tool.BusinessTool;
import com.llmbase.tool.ToolContext;
import com.llmbase.tool.ToolResult;

/**
 * memory.remember — store (or update) one piece of remembered generic information.
 * Scope <code>user</code> belongs to the acting user (any authenticated user may store
 * their own); scope <code>tenant</code> is global to the tenant and additionally
 * requires the write permission.
 */
public class MemoryRememberTool implements BusinessTool {

    @Override
    public String getName() {
        return "memory.remember";
    }

    @Override
    public String getDescription() {
        return "Remember generic information: scope 'user' (about the acting user) or "
                + "'tenant' (global to the whole tenant). Re-remembering a key updates its value.";
    }

    @Override
    public JSONObject getArgumentSchema() {
        JSONObject props = new JSONObject();
        props.put("scope", ArgValidator.prop("string", "'user' or 'tenant'"));
        props.put("key", ArgValidator.prop("string", "What the value is (e.g. name, fiscal_year)"));
        props.put("value", ArgValidator.prop("string", "The information to remember"));
        return ArgValidator.objectSchema(props, "scope", "key", "value");
    }

    @Override
    public String getRequiredPermission() {
        return Permissions.READ;
    }

    @Override
    public ToolResult execute(ToolContext ctx, JSONObject args) throws Exception {
        String scope = args.getString("scope");
        if (!"user".equals(scope)  &&  !"tenant".equals(scope))
            return ToolResult.failure("scope must be 'user' or 'tenant', not '" + scope + "'");
        if ("tenant".equals(scope)  &&  !ctx.getActor().has(Permissions.WRITE))
            return ToolResult.failure("Permission denied (" + Permissions.WRITE
                    + ") — tenant-wide memory requires the write permission");
        String key = MemoryService.normalizeKey(args.getString("key"));
        if (key.isEmpty())
            return ToolResult.failure("key must contain at least one letter or digit");
        long id = MemoryService.remember(ctx.getDb(), ctx.getActor(), scope, key,
                args.getString("value"));
        JSONObject data = new JSONObject();
        data.put("memoryId", id);
        data.put("scope", scope);
        data.put("key", key);
        return ToolResult.success(data, "Remembered (" + scope + "): " + key);
    }
}
