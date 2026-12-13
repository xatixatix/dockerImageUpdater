# Docker Browser Manager

A small, login-free MVP that lists every running Docker container and compares the
running image tag with the newest tag published in the registry.

## Stack

- **Backend:** Spring Boot 4.2.0 / Java 25 / Spring MVC + JDBC
- **Database:** PostgreSQL 16 (Docker)
- **Frontend:** Angular 21 (standalone, no login)
- **Docker integration:** `docker ps` + `docker inspect` via the Docker CLI,
  then Docker Hub / Registry v2 API lookups for the newest available tag

## Run it

### 1. PostgreSQL

From the project root:

```bash
docker compose up -d
```

This starts `docker-browser-manager-db` on port 5432 and creates
`docker_browser_manager`. The schema is created automatically by Spring Boot on
startup (`src/main/resources/schema.sql`).

If the container is already running from this workspace, just start it:

```bash
docker start docker-browser-manager-db
```

### 2. Backend

From the project root:

```bash
./mvnw spring-boot:run
```

The API listens on <http://localhost:8080>. Direct test:

```bash
curl http://localhost:8080/api/containers
```

If the Maven wrapper cannot download its distribution on your machine, use the
Maven bundled with IntelliJ (or any Maven 3.9+ install) with
`spring-boot:run`.

### 3. Frontend

```bash
cd frontend
npm install
npm start
```

Open <http://localhost:4200>. The Angular dev server proxies `/api` to the
backend on port 8080 (`frontend/proxy.conf.json`).

To preview the production build with the API proxied instead (used for
verification), run this from `frontend/`:

```bash
node serve.js   # http://localhost:8081
```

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

## Configuration

`src/main/resources/application.properties`:

- `app.docker-path` — Docker executable (default `docker`)
- `app.refresh-interval` — scheduled refresh (default 30s)
- `app.cache-ttl` — API cache (default 20s)
- `app.registry-cache-ttl` — registry lookup cache (default 10m)
- Datasource settings point at `localhost:5432/docker_browser_manager`
  (user/password `postgres`/`postgres` for the local container)

The backend shells out to the Docker CLI, so Docker must be installed and on the
PATH (or set `app.docker-path` to the full executable path).

## Notes

- There is no login by design; this is a local MVP. Add authentication before
  exposing it to a network.
- The database stores a snapshot of every refresh and keeps the last 24 hours.
- Docker Hub rate limits apply; registry lookups are cached.
- The current environment has one private/custom registry image
  (`atdr.meo.ws/...`), which returns `UNKNOWN` because that registry requires
  authentication. Docker Hub images are checked normally.