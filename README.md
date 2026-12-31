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

Load [notes.sql](notes.sql) once into an empty `notes` database. Never reimport it into an existing database.

Before replacing the JAR, stop the backend instances and back up the current JAR and database. On Ubuntu, [backup-notes.sh](scripts/backup-notes.sh) takes the deployed JAR path as its argument and writes to `~/notes-backups/`. Protect OSS data separately. A SQL dump cannot recover deleted objects.

Run `java -jar backend-<version>.jar` with the actual filename. All instances sharing a database must understand the same `notes_gc` tasks. Check login, upload, download, search, trash and restore.

## Storage and deletion

- Deploy the backend before Web and Android. Upgrading from 0.9.0 to 0.9.1 requires no database, OSS policy or environment changes.
- `POST /api/file/trash-batch/` accepts the form field `items` with 1–200 distinct `id:revision` pairs separated by commas. Both clients split larger selections into sequential requests. Each request commits or rolls back as a unit under the existing account lock.
- Before a whole-Trash operation, request `/api/file/trash-summary/` and show its count. Send the returned `snapshot` to `/api/file/restore-all/` or `/api/file/delete-all/`. The server rechecks all IDs and revisions, including unseen pages. Any membership change requires a fresh confirmation. Permanent deletion queues exact keys for cleanup in the same transaction.
- Downloads continue to use `/api/file/url/`. Clients can include `revision` to pin the file they selected. Each server instance limits concurrent download metadata checks to eight. The server checks ownership and state again before issuing each short-lived URL.
- Reserve `stage/<uid>/`, `objects/<uid>/` and `user/<uid>/` for a single database. Keep user IDs unique across deployments and restores.
- Trash keeps the object and frees the directory entry. Restore resolves the path, recreates missing folders and renames conflicting files. Trash, restore and permanent deletion require a file ID and revision.
- Account deletion removes the account, directories, active and trashed files, upload records and revoked sessions in one transaction. The same transaction queues exact object keys and two `@account-uploads/<uid>` tasks in `notes_gc`. A successful response confirms the database commit. OSS cleanup runs asynchronously.
- The worker aborts unfinished multipart uploads under all three account prefixes. It deletes only generated, unreferenced temporary objects under `stage/<uid>/` by listing. Permanent objects are deleted by their recorded keys. The first scan is due immediately and the second after 30 minutes to cover outstanding 15-minute STS grants. Each scan repeats until empty. Failures retry after the five-minute lease.

## Search

`POST /api/file/search/` accepts `scope=disk` for live files and non-root folders. The legacy `active` scope still returns files alone. `trash` returns deleted files only. Pass the opaque `next` value as `cursor` with the same scope and query. Use the pair of `directory` and `id` as each result's identity.

Names use Unicode NFKC normalization and locale-independent lowercasing. Exact matches, prefixes and substrings rank first. Space-separated terms may appear in any order. Ordered subsequences support abbreviations.

For Chinese names, enter at least two letters of toneless pinyin or initials. For example, `shuju`, `sjjg` and `shujujeigou` all match `数据结构`. Pinyin matches start at a syllable boundary. TinyPinyin uses one reading per character, so some polyphonic words may need a different spelling. Either `v` or `ü` works for `ü`.

Words and full pinyin allow one edit at 5–8 characters and two at 9–100, including adjacent swaps (bounded optimal string alignment distance). Queries of three to eight Han characters allow one edit inside a longer name. Initials and numbers alone get no spelling correction.

Each nonempty search streams names for one account and scope using [Connector/J row streaming](https://dev.mysql.com/doc/connector-j/en/connector-j-reference-implementation-notes.html). A bounded heap keeps 24 results and one lookahead. The server fetches paths and file details for that page only. Each additional page rescans the scoped names. Unfiltered Trash pages directly in SQL and can use the existing date and ID index.

## OSS cleanup permissions and lifecycle

Check the [RAM permissions](https://help.aliyun.com/zh/oss/user-guide/authorization-syntax-and-elements) of the backend identity that uses `ALIYUN_ACCESS_KEY_ID`. Add only missing grants to its existing policy. Keep each client STS session scoped to its single temporary object.

Replace `YOUR_BUCKET` with the bucket name in this cleanup policy. Keep the existing upload, download and STS permissions.

```json
{
  "Version": "1",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": ["oss:ListObjects"],
      "Resource": ["acs:oss:*:*:YOUR_BUCKET"],
      "Condition": {"StringLike": {"oss:Prefix": ["stage/*"]}}
    },
    {
      "Effect": "Allow",
      "Action": ["oss:ListMultipartUploads"],
      "Resource": ["acs:oss:*:*:YOUR_BUCKET"]
    },
    {
      "Effect": "Allow",
      "Action": ["oss:AbortMultipartUpload", "oss:DeleteObject"],
      "Resource": [
        "acs:oss:*:*:YOUR_BUCKET/stage/*",
        "acs:oss:*:*:YOUR_BUCKET/objects/*",
        "acs:oss:*:*:YOUR_BUCKET/user/*"
      ]
    }
  ]
}
```

Use [lifecycle rules](https://help.aliyun.com/zh/oss/user-guide/lifecycle-rules-based-on-the-last-modified-time) to cover abandoned uploads and late writes. Check existing rules for overlapping prefixes first.

| Prefix | Current objects | Incomplete multipart uploads |
| --- | --- | --- |
| `stage/` | Expire after 10 days, beyond the seven-day ticket window | Abort after 10 days |
| `objects/`, `user/` | Never expire by age | Optionally abort after 10 days |

If versioning is enabled or suspended, review [noncurrent versions and delete markers](https://help.aliyun.com/zh/oss/user-guide/configure-lifecycle-rules-to-manage-object-versions) separately. Cleanup uses unversioned deletes.
