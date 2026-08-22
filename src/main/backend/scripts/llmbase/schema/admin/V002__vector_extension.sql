-- pgvector: the embedding column type and cosine-distance operator used by
-- vector document retrieval.  An extension is a database-level object; it is
-- installed once, into the public schema, and every tenant schema reaches it
-- with an explicit public.vector qualification (tenant search_paths do not
-- include public).  Requires the pgvector package on the PostgreSQL server.
create extension if not exists vector schema public;
