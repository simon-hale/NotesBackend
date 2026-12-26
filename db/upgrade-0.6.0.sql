-- Existing databases only. Stop all writers. Back up first and run preflight.sql.
-- MySQL DDL commits implicitly. Run once with an abort-on-error client.
SET NAMES utf8mb4;
ALTER TABLE `file` ADD COLUMN object_key varchar(1023) COLLATE utf8mb4_bin NULL;
UPDATE `file` SET object_key=CONCAT('user/',user_id,'/',string_of_path,name)
 WHERE object_key IS NULL;
ALTER TABLE `file` MODIFY object_key varchar(1023) COLLATE utf8mb4_bin NOT NULL,
 ADD UNIQUE KEY uk_object_key ((CAST(UNHEX(SHA2(object_key,256)) AS BINARY(32))));
ALTER TABLE directory DROP FOREIGN KEY fk_directory_parent_owner;
ALTER TABLE directory ADD CONSTRAINT fk_directory_parent_owner FOREIGN KEY (parent_id,user_id)
 REFERENCES directory(id,user_id) ON DELETE RESTRICT;

-- A stage key is generated only by the server. filename uses the same collation as file.name.
CREATE TABLE notes_upload (
 stage_key varchar(96) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 user_id int NOT NULL,
 token_version int NOT NULL,
 parent_id int NOT NULL,
 filename varchar(100) NOT NULL,
 path_ids varchar(1000) NOT NULL,
 done tinyint NOT NULL DEFAULT 0,
 expires_at datetime(6) NOT NULL,
 KEY ix_target(user_id,parent_id,filename,done),
 KEY ix_expiry(expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- No cascading FK. Deletion tasks must survive account deletion and process restarts.
CREATE TABLE notes_gc (
 id bigint AUTO_INCREMENT PRIMARY KEY,
 object_key varchar(1023) COLLATE utf8mb4_bin NOT NULL,
 due_at datetime(6) NOT NULL,
 attempts int NOT NULL DEFAULT 0,
 KEY ix_due(due_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE notes_revoked (
 user_id int NOT NULL,
 jti char(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 expires_ms bigint NOT NULL,
 PRIMARY KEY (user_id,jti),
 KEY ix_expires(expires_ms)
) ENGINE=InnoDB;
