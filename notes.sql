-- MySQL 8.0.13+ / InnoDB. Run on an EMPTY database only.
-- Existing installations must use the one-time migration, never re-import this schema.
SET NAMES utf8mb4;

CREATE TABLE `user` (
  `id` int NOT NULL AUTO_INCREMENT,
  `username` varchar(100) NOT NULL,
  `password` varchar(100) NOT NULL,
  `token_version` int NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `directory` (
  `id` int NOT NULL AUTO_INCREMENT,
  `name` varchar(100) NOT NULL,
  `parent_id` int DEFAULT NULL,
  `user_id` int NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_directory_id_owner` (`id`,`user_id`),
  UNIQUE KEY `uk_directory_user_parent_name` (`user_id`,`parent_id`,`name`),
  -- Only roots contribute a non-NULL value to this unique index.
  UNIQUE KEY `uk_directory_one_root` ((IF(`parent_id` IS NULL, `user_id`, NULL))),
  KEY `directory_user_id_fk` (`user_id`),
  KEY `idx_directory_parent_owner` (`parent_id`,`user_id`),
  CONSTRAINT `directory_user_id_fk` FOREIGN KEY (`user_id`) REFERENCES `user` (`id`),
  CONSTRAINT `fk_directory_parent_owner` FOREIGN KEY (`parent_id`,`user_id`)
    REFERENCES `directory` (`id`,`user_id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `file` (
  `id` int NOT NULL AUTO_INCREMENT,
  `name` varchar(100) NOT NULL,
  `creation_time` datetime NOT NULL,
  `last_modified_time` datetime NOT NULL,
  `parent_id` int DEFAULT NULL,
  `revision` bigint NOT NULL DEFAULT 0,
  `trashed_at` datetime(6) DEFAULT NULL,
  `trash_path` json DEFAULT NULL,
  KEY `ix_file_trash` (`user_id`,`trashed_at`,`id`),
  `user_id` int NOT NULL,
  `type` varchar(20) DEFAULT NULL,
  `string_of_path` varchar(1000) DEFAULT NULL,
  PRIMARY KEY (`id`),
  `object_key` varchar(1023) COLLATE utf8mb4_bin NOT NULL,
  UNIQUE KEY uk_object_key ((CAST(UNHEX(SHA2(object_key,256)) AS BINARY(32)))),
  UNIQUE KEY `uk_file_user_parent_name` (`user_id`,`parent_id`,`name`),
  KEY `file_user_id_fk` (`user_id`),
  KEY `idx_file_parent_owner` (`parent_id`,`user_id`),
  CONSTRAINT `fk_file_parent_owner` FOREIGN KEY (`parent_id`,`user_id`)
    REFERENCES `directory` (`id`,`user_id`),
  CONSTRAINT `file_user_id_fk` FOREIGN KEY (`user_id`) REFERENCES `user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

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
