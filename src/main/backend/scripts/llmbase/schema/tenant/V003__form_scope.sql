-- Form scope (the master selector): a form may be SCOPED BY one of its
-- entity's reference fields.  When set, the built screen puts that reference
-- on the screen itself as the first control -- select the parent, and the grid
-- shows only that parent's records; nothing else on the screen does anything
-- until a selection is made.  The scope field is then implied for every record
-- on the screen, so it appears neither as a grid column nor in the editor.
--
-- Without this, a many-to-one reference had exactly one rendering: a dropdown
-- inside the add/edit popup -- which cannot express "pick the client first,
-- then work with that client's projects".
--
-- Tenant-neutral: runs with search_path set to the target schema; must not
-- name any schema.

alter table app_form add column scope_field_id bigint references app_field(field_id);
