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
that is expected. Docker Hub images are checked normally.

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

- `GET /api/containers` — current list (cache for 20s, refresh every 30s)
- `GET /api/containers?refresh=true` — force a Docker/registry refresh
- `POST /api/containers/refresh` — force a refresh

Each row contains the container id/name, image, current tag/digest, newest
tag/digest, an `UPDATE_AVAILABLE`, `UP_TO_DATE` or `UNKNOWN` status, runtime
status, ports and creation time. Private or auth-protected registries return
`UNKNOWN` with a `registryNote` explaining why.

## How the newest tag is chosen

- Docker Hub tags are read through the Hub API (up to 10 pages, cached 10 minutes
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
`DOCKER_HOST=unix:///var/run/docker.sock`, and overrides the
refresh/cache timers to 30s/20s/10m.

For a host/dev run, `src/main/resources/application.properties` uses:

- `app.docker-path` — Docker executable (default `docker`)
- `app.refresh-interval` — scheduled refresh (default 30s)
- `app.cache-ttl` — API cache (default 20s)
- `app.registry-cache-ttl` — registry lookup cache (default 10m)
- Datasource settings point at `localhost:5554/docker_browser_manager`
  (user/password `postgres`/`postgres` for the local container)

The backend shells out to the Docker CLI, so Docker must be installed and on the
PATH (or set `app.docker-path` to the full executable path). The backend image
includes the Docker CLI and expects `/var/run/docker.sock` to be mounted.

## Notes

- There is no login by design; this is a local MVP. Add authentication before
  exposing it to a network. Mounting the Docker socket is also powerful: treat
  the backend/ports as trusted-local-only.
- The API serves the latest database snapshot as a whole, so removed containers
  disappear on the next refresh instead of lingering from older snapshots.
- The database stores a snapshot of every refresh and keeps the last 24 hours.
- Docker Hub rate limits apply; registry lookups are cached.
- The app's own locally built images (backend/frontend) have no public registry
  repository, so they show `UNKNOWN` / "repository not found". This is expected.
- The current environment has one private/custom registry image
  (`atdr.meo.ws/...`), which returns `UNKNOWN` because that registry requires
  authentication. Docker Hub images are checked normally.