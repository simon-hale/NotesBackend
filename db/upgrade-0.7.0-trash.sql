-- From NotesBackend 0.7.0 only. Stop all instances and back up first.
-- Run once on the selected database. MySQL DDL commits implicitly.
-- Keep fk_file_parent_owner, uk_file_user_parent_name and uk_object_key.
-- NULL parent_id detaches a trashed file and releases the active name.
ALTER TABLE `file`
  MODIFY COLUMN parent_id int NULL,
  ADD COLUMN revision bigint NOT NULL DEFAULT 0,
  ADD COLUMN trashed_at datetime(6) NULL,
  ADD COLUMN trash_path json NULL,
  ADD KEY ix_file_trash (user_id,trashed_at,id);
