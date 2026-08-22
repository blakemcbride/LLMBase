-- Re-point stored permission names onto the current prefix.
--
-- Permission strings live per tenant in llm_role_permission.  An earlier
-- release of this system stored them under a different prefix; the engine now
-- issues the 'llmbase.*' names (com.llmbase.security.Permissions), so a tenant
-- created under the old naming must have its granted permissions renamed or
-- every check against them would fail.  Written against any legacy prefix
-- rather than one literal name: everything whose first dotted segment is not
-- 'llmbase' is re-prefixed, and tenants created since V001 already carry the
-- current names, which makes this script a no-op for them.

-- Defensive: if a role somehow already holds both spellings, drop the legacy
-- one so the rename cannot collide with the (role_id, permission) primary key.
delete from llm_role_permission old
 where old.permission like '%.%'
   and old.permission not like 'llmbase.%'
   and exists (select 1
                 from llm_role_permission cur
                where cur.role_id = old.role_id
                  and cur.permission = 'llmbase.'
                      || substring(old.permission from position('.' in old.permission) + 1));

update llm_role_permission
   set permission = 'llmbase.' || substring(permission from position('.' in permission) + 1)
 where permission like '%.%'
   and permission not like 'llmbase.%';
