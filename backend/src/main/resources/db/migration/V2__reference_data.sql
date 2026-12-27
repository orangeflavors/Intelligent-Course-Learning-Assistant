-- Built-in deterministic local embedding space. The 1024-dimension tokens are produced by the
-- replaceable EmbeddingPort implementation (see cn.icla.ai.LocalHashEmbedding).
INSERT INTO embedding_space
  (id, provider, model_id, model_revision, dimension, distance, collection_name, status, activated_at)
VALUES
  ('local-hash-1024', 'icla-local', 'icla-hash-ngram', 'v1', 1024, 'COSINE', 'icla_chunks_local_v1', 'ACTIVE',
   '2026-01-01T00:00:00.000Z');
