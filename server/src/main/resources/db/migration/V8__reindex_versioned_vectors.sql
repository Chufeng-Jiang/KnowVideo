-- Reindex existing completed chunks into version-scoped Qdrant points.
-- Existing pending work is preserved, including partially vectorized chunks.
INSERT INTO agent_checkpoints(media_id, checkpoint_key, stage, payload)
SELECT c.media_id, CONCAT('vector:pending:', SUBSTRING(c.checkpoint_key, 7)),
       'CHUNKS_COMPLETED', 'true'
FROM agent_checkpoints c
JOIN media_files m ON m.id=c.media_id
WHERE c.checkpoint_key LIKE 'media:chunks:v2:%'
  AND c.checkpoint_key NOT LIKE '%:part:%'
  AND c.stage='CHUNKS_COMPLETED'
  AND c.payload IS NOT NULL
ON DUPLICATE KEY UPDATE checkpoint_key=VALUES(checkpoint_key);

