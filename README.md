# Notes Backend

Spring Boot API for [Notes Web](https://github.com/simon-hale/NotesFrontend) and [Notes Android](https://github.com/simon-hale/NotesAndroid). MySQL stores accounts, directories and file metadata. A private Alibaba Cloud OSS bucket stores file contents.

## Build and configure

Use JDK 21, the Maven Wrapper, MySQL 8.0.13+ with InnoDB and TLS, and an HTTPS reverse proxy. Run commands from the repository root.

1. On the first build, copy [application.properties.example](src/main/resources/application.properties.example) to `src/main/resources/application.properties`. Keep the existing local file across upgrades.
2. Set the upload role ARN, bucket, STS region, OSS region and endpoint suffix. For Shanghai, use `cn-shanghai`, `oss-cn-shanghai` and `.aliyuncs.com`. Keep the credential placeholders intact. Registration defaults to disabled.
3. Run `.\mvnw.cmd clean package` in PowerShell or `sh mvnw clean package` on Linux or macOS. Use the release JAR in `target/`. Check the project version in [pom.xml](pom.xml) before packaging.

Maven packages the ignored properties file in the JAR. Rebuild after editing it. Keep external overrides out of the deployment directory and its `config/` subdirectory unless deliberately configured.

| Runtime variable | Setting |
| --- | --- |
| `SERVER_PORT` | Loopback port used by the reverse proxy |
| `DB_USERNAME`, `DB_PASSWORD` | Dedicated application account for the `notes` database |
| `CORS_ALLOWED_ORIGINS` | Comma-separated HTTPS origins without paths or trailing slashes |
| `JWT_KEY` | Stable Base64-encoded random secret of at least 32 bytes before encoding |
| `ALIYUN_ACCESS_KEY_ID`, `ALIYUN_ACCESS_KEY_SECRET` | Backend RAM credentials |

Load these variables in the process environment. Restart the service after changing them. Proxy `/api/` to the backend without stripping the prefix.

## Install or upgrade

| Database state | Action |
| --- | --- |
| Empty `notes` database | Load [notes.sql](notes.sql) once. |
| Original 0.7.0 schema with `object_key` and no trash fields | Back up first, then apply [db/upgrade-0.7.0-trash.sql](db/upgrade-0.7.0-trash.sql) once as a database administrator. |
| Trash schema already installed | Skip this migration. A partial schema needs investigation before continuing. |

Check `SHOW CREATE TABLE notes.file` for nullable `parent_id`, columns `revision`, `trashed_at`, `trash_path`, and index `ix_file_trash`. Identify the schema by its structure even if the JAR name has stayed the same.

1. Stage new artifacts separately. Let uploads finish, stop all backend writers and record the file count.
2. On Ubuntu, run [backup-notes.sh](scripts/backup-notes.sh) with the current JAR, for example `bash scripts/backup-notes.sh ./backend-0.8.0.jar`. Keep its private output in `~/notes-backups/` and copy it off the server. Save the previous web build and signed APK. Protect OSS data separately.
3. Apply only the required migration. Check the schema and file count. A first trash migration starts with zero trashed files. Stop on any error.
4. Run `java -jar backend-<version>.jar` with the actual new filename. Check startup and database access. Deploy the matching web and Android builds. Test login, download, search, trash and restore.
5. If validation fails, pause writes. Test the backup in an isolated database and reconcile OSS changes before rollback. A SQL dump cannot recover deleted OSS content.

## Storage and deletion

- Uploads use temporary `stage/` keys. The backend publishes to `objects/` and still reads legacy `user/` keys. Preserve both permanent prefixes. Scope expiry of abandoned objects and multipart uploads to `stage/` with enough time for the seven-day upload window.
- Trash keeps the object and frees the directory entry. Restore resolves the path, recreates missing folders and renames conflicting files. Trash, restore and permanent deletion require a file ID and revision.
- Deleting an account removes the account, all its directories, active and trashed files, upload records and revoked sessions in a transaction. Registered objects enter `notes_gc` for asynchronous cleanup. Finish or cancel uploads on every device first.
