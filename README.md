# Docker Browser Manager

A small, login-free MVP that lists every running Docker container and compares the
running image tag with the newest tag published in the registry.

## Stack

- **Backend:** Spring Boot 4.2.0 / Java 25 / Spring MVC + JDBC
- **Database:** PostgreSQL 16 (Docker)
- **Frontend:** Angular 21 (standalone, no login)
- **Docker integration:** `docker ps` + `docker inspect` via the Docker CLI,
  then Docker Hub / Registry v2 API lookups for the newest available tag

## Run it with Docker Compose (all services)

From the project root:

```bash
docker compose up --build
```

Open <http://localhost:8089>.

Services:

- `db` — PostgreSQL 16, data in the `db-data` volume, PostgreSQL reachable on
  host `127.0.0.1:5554` (mapped to container port 5432) for local tooling.
- `backend` — Spring Boot on port 8090; mounts `/var/run/docker.sock` so it can
  list the Docker daemon's containers.
- `frontend` — Nginx serving the Angular build on host port 8089 (container
  port 80) and proxying `/api` to the backend.

Direct API: <http://localhost:8090/api/containers>

Stop everything:

```bash
docker compose down
```

Add `-v` to `docker compose down` to also delete the database volume. Rebuild or
restart one service with `docker compose up -d --build` or
`docker compose up -d --build backend`.

The backend needs the Docker socket. That gives it effectively full control of
the Docker daemon (equivalent to root on the host/Pi), so keep this on a trusted
local machine and do not expose ports 8090/8089 to the internet. There is no
login.

Because the backend lists every container through the socket, the app's own
backend/frontend/database containers appear in the table. Images built locally
but not pushed to a public registry show `Unknown` / "repository not found";
that is expected. When a repository returns `repository not found`, the app
stops checking it on the periodic refresh and skips it until a manual check or
restart. The 24-hour scan retries Docker Hub repositories (and rechecks the
other registries' cached values); a manual check clears the suppression for all
registries. Docker Hub images are checked normally.

### Raspberry Pi 5

Run the same commands on the Pi with Docker Engine (not Docker Desktop).
`docker compose up --build` builds for the Pi's arm64 architecture; the base
images used here (Temurin, Node Alpine, Nginx Alpine, PostgreSQL, Docker CLI)
have arm64 variants. If you build elsewhere, build/push for `linux/arm64` and
set the platform appropriately. The backend still needs access to the host's
Docker socket.

### Development without Compose

The Compose stack is the supported all-in-one setup. For separate processes:

1. Start the database: `docker compose up -d db` (port 5554 is bound to
   localhost).
2. Backend: `./mvnw spring-boot:run` (or IntelliJ's Maven). The defaults in
   `application.properties` point at `localhost:5554`.
3. Frontend: `cd frontend && npm install && npm start`, then open
   <http://localhost:4200>.

If the Maven wrapper cannot download its distribution, use the Maven bundled
with IntelliJ or any Maven 3.9+ install.

## API

- `GET /api/containers` — current list (list cache for 20s, container refresh every 30s; version lookups are cached for 24h)
- `GET /api/containers?refresh=true` — force a Docker/registry lookup for the list (cached values may still be used)
- `POST /api/containers/refresh` — force a list refresh
- `POST /api/containers/check` — run a full check immediately: clear caches and not-found suppressions, re-check all images, update the list, and send notifications for new updates
- `GET /api/settings` — email notification settings; the SMTP password is never returned (`smtpPasswordSet` says whether one is stored)
- `PUT /api/settings` — save notification settings. A blank `smtpPassword` keeps the stored password.
- `POST /api/settings/test` — send a test email using the saved settings

Each row contains the container id/name, image, current tag/digest, newest
tag/digest, an `UPDATE_AVAILABLE`, `UP_TO_DATE` or `UNKNOWN` status, runtime
status, ports and creation time. Private or auth-protected registries return
`UNKNOWN` with a `registryNote` explaining why.

## How the newest tag is chosen

- Docker Hub tags are read through the Hub API (up to 10 pages, cached 24h
  per repository).
- The highest semantic version wins. Prefer an exact/base tag (`19.0`,
  `1.30.9`) over variant tags such as `-alpine`, `-slim`, `-bookworm`, then
  `latest`, then any variant.
- Other registries use the Registry v2 API with the anonymous token flow. Public
  anonymous registries work; private ones need credentials outside this MVP.

## How the current version is shown

- Image labels/env (`org.opencontainers.image.version`, `VERSION`,
  `IMMICH_BUILD_IMAGE`, etc.) are used when present.
- For floating tags such as `latest` with no image metadata, the backend runs
  `<entrypoint> --version` inside the container (cached per container/image) and
  parses the first version-like token. That is how the running cloudflared
  version is displayed.
- Disable the probe with `app.probe-floating-tag-versions=false`; change
  `app.version-probe-timeout` (default 3s) if a slow image needs more time.
  The probe only runs for floating tags without metadata and skips shell/script
  entrypoints.

## Configuration

Compose sets `POSTGRES_PASSWORD` (default `postgres`), points the backend at
`db:5432` (the DB container listens on 5432; host port 5554 maps to it), sets
`DOCKER_HOST=unix:///var/run/docker.sock`, and overrides the timers to
30s/20s/24h/24h.

For a host/dev run, `src/main/resources/application.properties` uses:

- `app.docker-path` — Docker executable (default `docker`)
- `app.refresh-interval` — container list refresh (default 30s)
- `app.cache-ttl` — API snapshot cache (default 20s)
- `app.registry-cache-ttl` — registry lookup cache (default 24h)
- `app.registry-max-tag-pages` — max tag pages per generic registry (default 500); if a repository exceeds it, the app reports Unknown instead of a possibly stale newest tag
- `app.scan-interval` — full version scan and email check (default 24h)
- Datasource settings point at `localhost:5554/docker_browser_manager`
  (user/password `postgres`/`postgres` for the local container)

The backend shells out to the Docker CLI, so Docker must be installed and on the
PATH (or set `app.docker-path` to the full executable path). The backend image
includes the Docker CLI and expects `/var/run/docker.sock` to be mounted.

## Email notifications

Open **Settings** from the dashboard (or `/settings`), enable the notification
switch, enter the recipient and SMTP settings, then use **Send test email**.
Version checks run at startup and every 24 hours. When a new image digest is
found, one email is sent listing the containers that have that update; updates
that were already notified are not emailed again until a newer digest appears.
Disabling the switch stops emails while the version scan continues.

Use **Check for updates** on the dashboard to run the same full scan immediately.
A manual check bypasses the "repository not found" suppression for every
registry; the 24-hour scan retries Docker Hub not-found repositories but leaves
generic-registry not-found repositories suppressed until a manual check or
restart. Other failures (authentication, rate limiting, network errors) keep the
existing short retry instead of being permanently skipped.

The SMTP password is stored in the app database and is never returned by
`GET /api/settings`; leave it blank when saving to keep the stored password.
Ports 587 and 465 use STARTTLS/SSL automatically; other ports send without TLS.
The settings are stored in `app_settings` and notification state in
`docker_update_notification`. Keep the deployment on a trusted network — the
app has no login and the API can change these settings.

## Notes

- There is no login by design; this is a local MVP. Add authentication before
  exposing it to a network. Mounting the Docker socket is also powerful: treat
  the backend/ports as trusted-local-only.
- The API serves the latest database snapshot as a whole, so removed containers
  disappear on the next refresh instead of lingering from older snapshots.
- The database stores a snapshot of every refresh and keeps the last 24 hours.
- Docker Hub rate limits apply; registry lookups are cached.
- The app's own locally built images (backend/frontend) have no public registry
  repository, so they show `UNKNOWN` / "repository not found". This is expected;
  the app skips them on periodic checks and retries them on a manual check or
  restart (and on the 24h scan for Docker Hub).
- The current environment has one private/custom registry image
  (`atdr.meo.ws/...`), which returns `UNKNOWN` because that registry requires
  authentication. Docker Hub images are checked normally.