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
    REFERENCES `directory` (`id`,`user_id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `file` (
  `id` int NOT NULL AUTO_INCREMENT,
  `name` varchar(100) NOT NULL,
  `creation_time` datetime NOT NULL,
  `last_modified_time` datetime NOT NULL,
  `parent_id` int NOT NULL,
  `user_id` int NOT NULL,
  `type` varchar(20) DEFAULT NULL,
  `string_of_path` varchar(1000) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_file_user_parent_name` (`user_id`,`parent_id`,`name`),
  KEY `file_user_id_fk` (`user_id`),
  KEY `idx_file_parent_owner` (`parent_id`,`user_id`),
  CONSTRAINT `fk_file_parent_owner` FOREIGN KEY (`parent_id`,`user_id`)
    REFERENCES `directory` (`id`,`user_id`),
  CONSTRAINT `file_user_id_fk` FOREIGN KEY (`user_id`) REFERENCES `user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
