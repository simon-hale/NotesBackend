# Notes-Backend

This is the backend of my personal cloud storage project *Notes*, **a truly exquisite project**. 

The project is already running on a server. 

Backend architecture: Spring Boot + MySQL + Alibaba Cloud OSS, responsible for backend logic processing, file structure storage, and file storage respectively.

This website also supports online preview of PDF, Markdown, and Office files, which is of course implemented on the [Frontend](https://github.com/simon-hale/NotesFrontend "click to jump").

## Configuration

Build with JDK 21 and the Maven Wrapper. The server runs Java 21, MySQL 8.0.13+ with TLS and an HTTPS reverse proxy. Notes stores file contents in a private Alibaba Cloud OSS bucket.

### Local build settings

From the repository root, create the local file **once**. Keep your existing file when upgrading.

```powershell
if (-not (Test-Path src/main/resources/application.properties)) {
    Copy-Item src/main/resources/application.properties.example src/main/resources/application.properties
}
```

On Linux or macOS, use `cp -n src/main/resources/application.properties.example src/main/resources/application.properties`.

- Commit `application.properties.example`. Git ignores `application.properties`, which Maven packages inside the JAR.
- Set the upload role ARN, bucket and region in the local file. For Shanghai, use `cn-shanghai` for STS and `oss-cn-shanghai` for OSS. Keep `.aliyuncs.com` as the domain suffix.
- Keep the environment variable placeholders intact. Credentials belong in the server environment. The default configuration binds to `127.0.0.1`, requires MySQL TLS and disables registration.

### Runtime environment

Set these seven variables in the environment of the process that starts the JAR. A normal build needs neither production credentials nor a local MySQL instance.

| Variable | Value |
| --- | --- |
| `SERVER_PORT` | Backend port matching the reverse proxy upstream, e.g. `8080` |
| `DB_USERNAME` | Dedicated application account for the `notes` database |
| `DB_PASSWORD` | Password for that account |
| `CORS_ALLOWED_ORIGINS` | Exact HTTPS origins, comma-separated, e.g. `https://notes.example.com`. Omit paths and trailing slashes. |
| `JWT_KEY` | Base64-encoded random secret of at least 32 bytes before encoding. Keep it stable across deployments. |
| `ALIYUN_ACCESS_KEY_ID` | Access key ID for the backend RAM identity |
| `ALIYUN_ACCESS_KEY_SECRET` | Matching access key secret |

### Database and storage

- For a fresh, empty database, load [notes.sql](notes.sql).
- To upgrade from 0.6.0, stop all writers and back up the database. Run [preflight.sql](db/preflight.sql). Once all four result sets are empty, run [upgrade-0.6.0.sql](db/upgrade-0.6.0.sql) **once**. Skip these scripts on an upgraded database.
- The backend assumes an upload role for direct uploads to `stage/` and publishes files under `objects/`. Existing `user/` keys remain valid. Use `file.object_key` to locate files after a rename. Keep current files under `objects/` and `user/` out of lifecycle expiration rules.

## Build and deploy

From the repository root on Windows, run the following in PowerShell.

```powershell
.\mvnw.cmd clean package
```

On Linux or macOS, run `sh mvnw clean package`. Upload `target/backend-0.7.0.jar` to the server. After stopping the previous instance, start the new JAR from the deployment directory with the runtime environment loaded.

```bash
java -jar backend-0.7.0.jar
```

Keep the deployment directory free of external `application.properties` overrides, including under `config/`, when using the packaged settings. Rebuild after changing a packaged setting. For a server environment change, reload the environment and restart the process.

Serve the web client over HTTPS and proxy `/api/` to the loopback address without stripping the prefix. A GET request to `/api/user/csrf/` should return HTTP 200.
