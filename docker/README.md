# Running DCAT.Atlas in a container

This directory holds the container packaging for the DCAT.Atlas runtime (F-23/F-24).

| Path | What it is |
|---|---|
| `dcatatlas/Dockerfile` | Two-stage image: a temurin stage that lays out the directory tree, a distroless stage that runs it |
| `dcatatlas/build.gradle` | `prepareDocker` — stages the exported runtime jar into `dcatatlas/content/` |
| `dockercompose/docker-compose.yml` | Single-container deployment, local bare repository — **the supported default** |
| `dockercompose/docker-compose.remote.yml` | Single-container deployment, local repository **mirrored** to a remote over SSH |

## Build

Export and stage are **two separate commands**. They cannot be wired together: the bnd
workspace *settings* plugin only includes the bnd projects it believes the requested task
paths need, so invoking `:docker:dcatatlas:prepareDocker` on its own yields a project graph
of just `[cnf, docker]` — any `dependsOn` on the runtime project fails at configuration time
with `Project with path ... could not be found`.

```bash
./gradlew :org.eclipse.fennec.dcat.atlas.runtime:export.docker
./gradlew :docker:dcatatlas:prepareDocker
docker build -t eclipse-fennec/dcat.atlas:latest docker/dcatatlas
```

`export.docker` does not track the resolved run bundles as task inputs, so it will report
`UP-TO-DATE` after you change a bundle or a `.bndrun`. When in doubt:

```bash
rm -rf org.eclipse.fennec.dcat.atlas.runtime/generated/distributions
./gradlew :org.eclipse.fennec.dcat.atlas.runtime:export.docker --rerun-tasks
```

## Published images

CI builds and pushes the image; you do not have to build it yourself to run it. A verified
push to `snapshot` publishes the `snapshot` tag, a verified push to `main` the `latest` tag.
Both also push an immutable tag carrying the bundle version bnd stamped into the build
(`1.0.0.<yyyyMMddHHmm>-SNAPSHOT`), and both go to Docker Hub and GHCR:

```bash
docker pull docker.io/eclipsefennec/dcat.atlas:snapshot
docker pull ghcr.io/eclipse-fennec/dcat.atlas:snapshot
```

Images are `linux/amd64` and `linux/arm64/v8`. The snapshot image is also rebuilt every Monday,
so it picks up the fixes of its base image. The workflows are
`.github/workflows/snapshot.yml` and `release.yml`, both calling the repo-local
`reusable-container.yml` — the same layout as event.atlas and model.atlas, except that the
runtime jar is exported in the container job itself (with the two Gradle commands above)
rather than downloaded from a Maven release build. The Docker Hub push needs the
`DOCKER_USERNAME` and `DOCKER_API_TOKEN` secrets, inherited by the reusable from the
calling workflow.

Every push and every PR also runs `.github/workflows/runtime-smoke.yml`: it builds the image
the same way (without pushing it), starts it with a minimal test shape from
`.github/runtime-smoke/shapes/`, waits for `/health/ready`, runs the API round trip in
`.github/runtime-smoke/check.sh` and fails on errors in the container log. The check script
works against any instance started with that shape, the container as well as a local
`docker.jar`: `.github/runtime-smoke/check.sh http://localhost:8080`.

The compose files below name the locally built `eclipse-fennec/dcat.atlas:latest`; point
their `image:` at one of the tags above to run a published image instead.

## Run

```bash
docker run -d --name dcat-atlas -p 8080:8080 \
  -v dcat-store:/opt/dcat/store.git \
  -v /path/to/shapes:/opt/dcat/shapes:ro \
  -v /path/to/vocabularies:/opt/dcat/vocabularies:ro \
  eclipse-fennec/dcat.atlas:latest
```

or, from `dockercompose/`, `docker compose up` (set `DCAT_SHAPES_DIR`, `DCAT_VOCAB_DIR` and
`PUBLIC_BASE_URL` first). For a remote store see [Remote repositories](#remote-repositories)
below and use `docker compose -f docker-compose.remote.yml up`.

## Configuration

Every setting is env-driven, interpolated into the OSGi configuration by the Felix ConfigAdmin
interpolation plugin. The configuration itself lives in
`org.eclipse.fennec.dcat.atlas.config.docker/configs/config.json`.

| Variable | Default | Meaning |
|---|---|---|
| `HTTP_PORT` | `8080` | Port the runtime listens on inside the container |
| `CONTEXT_PATH` | `/` | Servlet context path prefix |
| `GIT_REPO` | `/opt/dcat/store.git` | The bare git repository holding the store. A path keeps it on disk; a URL switches to an in-memory mirror of that remote |
| `GIT_REMOTE` | *(empty)* | Remote URL an on-disk `GIT_REPO` is mirrored to. Commits stay durable locally **and** are pushed there. Refused if `GIT_REPO` is itself a URL |
| `GIT_BRANCH` | `main` | Branch the store commits onto |
| `GIT_AUTHOR_NAME` | `DCAT.Atlas` | Name on every commit the store writes. Identifies the portal in the history, not the client that made the request — who changed what is the commit message's business |
| `GIT_AUTHOR_EMAIL` | `dcat-atlas@example.org` | Email on every commit the store writes. An `example.org` address is deliberate: it is a machine identity, and a real-looking one invites a reply |
| `GIT_PUSH_ON_COMMIT` | `true` | Push after every commit. A no-op for a local repository; **do not turn it off for a remote** — a remote is held in memory, so an unpushed commit is lost on restart. The container default is `true` although the component's own default is `false`, so the dangerous combination cannot arise by omission |
| `GIT_SSH_PRIVATE_KEY` | *(empty)* | **Path to** the private key file authenticating against an SSH remote. Empty means no key, and then the SSH stack is never built at all |
| `GIT_SSH_PRIVATE_KEY_PWD` | *(empty)* | Passphrase, if the key is encrypted |
| `GIT_SSH_KNOWN_HOSTS` | *(empty)* | **Path to** an OpenSSH `known_hosts` file verifying the git host. Empty falls back to `~/.ssh/known_hosts`, which does not exist in a distroless image |
| `GIT_USERNAME` / `GIT_PASSWORD` | *(empty)* | Credentials for an `https://` remote instead. Unused for SSH |
| `STORE_BASE_PATH` | `dcat` | Folder inside the repository the collections live under |
| `PUBLIC_BASE_URL` | **none — required** | Base that stored, host-free identities are rendered under at read time. Must be the absolute URL clients actually reach the portal on (behind a proxy, *not* the address the container sees). There is deliberately no default: it becomes the host in every rendered `about`, so a wrong one silently advertises somebody else's IRIs. Unset, the container fails to start. |
| `ODATA_ENABLED` | `true` | Build the OData snapshot and serve `/odata`. **On by default on purpose** — the component's own default is `false` so that nothing arrives by omission, but a deployment using this configuration is meant to serve the endpoint. Off costs the endpoints and the memory the snapshot needs, nothing else. See the note on memory below |
| `ODATA_RECONCILE_INTERVAL_S` | `300` | How often the snapshot is reconciled with the store even though no change was announced. Not a poll: the pass skips while the store revision is unchanged |
| `ODATA_BASE_URL` | *(empty)* | Absolute public URL of the **OData root** — the `PUBLIC_BASE_URL` host with `/odata` in place of `/rest`. Needed only when a proxy rewrites the path: an entity is fetched with `$entity?$id=<canonical URL>`, and unset, the root is derived from what the container sees, so an absolute id carrying the public prefix answers `400`. A client sending the id *relative* to the service root is unaffected either way |
| `ODATA_TRUST_FORWARDED` | `false` | Derive the OData root from `X-Forwarded-Host`/`-Proto`/`-Prefix` instead of `ODATA_BASE_URL`. Only turn this on if the gateway strips those headers from client requests |
| `MODEL_VALIDATE` | `true` | Refuse a write whose entity violates the model's own OCL constraints or declared multiplicities. This is the model's floor and travels with it — independent of `SHACL_ENFORCE`, which is the operator's DCAT-AP.de layer on top |
| `FORMAT_BACKFILL` | `true` | Once per start, complete `dct:format` from `dcat:mediaType` on the distributions **already stored**. New writes are completed regardless, so this only concerns existing data and is safe to turn off once a store has been through it |
| `ADDITIONAL_OWNED_BASES` | *(empty)* | Extra bases to fold inbound as ours, beyond `PUBLIC_BASE_URL` and the logical base. A migration aid for absorbing data written under an old hostname. **Expected to stay empty** — if a fresh deployment needs entries, something else is wrong |
| `CALLER_HEADER` | `X-Atlas-Client` | Request header the gateway (APISix/Keycloak) writes the authenticated client id into. It decides which system-generated resources a request may change, so **the gateway must also strip any copy a client sent**. The name is the gateway's choice and the two have to agree — a mismatch makes every request anonymous rather than failing |
| `SPARQL_ENABLED` | `true` | Build the in-memory RDF projection and serve `/rest/sparql`. On by default on the same reasoning as `ODATA_ENABLED`. Off costs the endpoint and the memory the projection needs, nothing else — the graph is rebuilt from the store on every start, so none of it is persistent state |
| `SPARQL_QUERY_TIMEOUT_MS` | `30000` | Wall-clock budget for one query; `0` disables it. This is the real protection against an unbounded query — "rooted" queries are an expectation, not a guard, and ARQ will execute whatever it is given |
| `SPARQL_MAX_ROWS` | `10000` | Row cap on `SELECT` results, applied by wrapping the query in a `LIMIT`, so an over-large result is **truncated rather than refused**; `0` disables the cap |
| `SPARQL_RECONCILE_INTERVAL_S` | `300` | Interval of the store/graph reconciliation pass; `0` disables it. It re-reads the stores, so it is not free — it bounds how long the projection can be silently wrong, it is not a poll |
| `SHACL_SHAPES_DIR` | `/opt/dcat/shapes` | Directory of `*.ttl` SHACL shapes |
| `SHACL_VOCAB_DIR` | `/opt/dcat/vocabularies` | Directory of controlled-vocabulary files — **must also contain the DCAT ontology**, see below |
| `SHACL_ENFORCE` | `true` | Reject writes that do not conform |
| `INITIAL_RESOURCES_DIR` | *(empty)* | Folder of `*.xmi` resources to store on startup, unmanaged — see [Initial resources](#initial-resources). Empty seeds nothing |
| `INITIAL_RESOURCES_HALT` | `true` | Stop the container when that folder cannot be seeded, instead of serving a portal without it |

### `ODATA_ENABLED` and `SPARQL_ENABLED` are both on, and that costs memory twice

With the shipped defaults the store is held in memory **twice over**: once as the OData
snapshot of the four collections, once as the SPARQL projection's RDF graph. Both are
disposable views rebuilt from the store on every start, so neither is persistent state and
turning either off loses nothing but its endpoint — but a container being sized has to count
both, and a portal that serves neither query interface should set both to `false` rather than
pay for them.

Each is on by default because a deployment using this configuration is meant to serve it. The
components themselves default to `false` and take `ConfigurationPolicy.REQUIRE`, so a runtime
that never names them gets nothing — neither endpoint can arrive by omission.

### The vocabulary directory needs the DCAT ontology

Mount [`https://www.w3.org/ns/dcat.ttl`](https://www.w3.org/ns/dcat.ttl) into the vocabulary
directory along with the authority tables. The tables make coded values resolvable; the ontology
makes *classes* resolvable, and the catalogue-record shape constrains `foaf:primaryTopic` against
`dcat:Resource` — a supertype. A graph that knows the target is a `dcat:Dataset`, but not that
`dcat:Dataset rdfs:subClassOf dcat:Resource`, cannot satisfy it, and with `SHACL_ENFORCE=true`
**every attempt to add a member to a catalog is refused with `422`**.

Measured on the integration suite run with enforcement on: adding the file turned 15 failures into
5, and the 10 it fixed were all catalog membership, cascade delete and referential integrity. It
broke nothing. The remaining 5 are tests whose own premise is that SHACL is off.

## Endpoints

With the defaults above:

| Endpoint | Purpose |
|---|---|
| `GET /health/live` | Liveness — 200 while the process is up. Never depends on the store or the shapes; a restart does not mount a volume. |
| `GET /health/ready` | Readiness — 200 when the stores are writable and shapes are loaded, else 503. |
| `/rest/...` | The read API (`/rest/catalogs`, `/rest/datasets`, ...) |
| `/rest/admin/...` | The write API |
| `/rest/sparql` | SPARQL queries over the in-memory projection, while `SPARQL_ENABLED` |
| `/odata/...` | OData 4.01, read-only, while `ODATA_ENABLED` |

### The gateway has to route `/odata` itself

Turning `ODATA_ENABLED` on only makes the container serve the endpoint; a deployment behind a
gateway also needs a route for `/odata` next to the one for `/rest`. Without it the path falls
through to whatever the gateway serves by default — a portal that answers `200` with the UI's
HTML for every OData request, which is harder to diagnose than a `404`.

**No CORS headers are sent for `/odata`.** A browser client on another origin is the gateway's
business, not the runtime's, so the gateway is where the headers belong — along with
`ODATA_BASE_URL`, since a gateway that rewrites the path is also the reason that variable
exists.

## Volumes

`/opt/dcat/store.git` is the only writable mount: a **bare** git repository, so commits go
straight into the object database and no working tree is ever checked out. The collection
folders under `dcat/` (`catalogs/`, `datasets/`, `data-services/`, `dataset-series/`) appear
as tree entries on first write; distributions have no folder, because `dcat:distribution` is
containment and they live in their Dataset's blob (FR-10).

The image **ships an initialised bare repository** at that path, owned by uid 65532. This is
not an optimisation: the runtime stage is distroless, so there is no shell and no `git` to run
`git init` in, and `GitServiceImpl` only ever *searches* for a repository, never creates one.
Pointed at a path that is not a repository it refuses to activate with a message naming the
path and the `git init --bare` command that would fix it (EU-11 in
[`../docs/emf-util-git-issues.md`](../docs/emf-util-git-issues.md)) — clear, but still a
container that does not come up.

Which mount type you use therefore matters:

- a **named volume** (`-v dcat-store:/opt/dcat/store.git`) is seeded by Docker from the image
  content the first time it is used, so the container is self-starting;
- a **bind mount** is never seeded and shadows the image's repository with the host
  directory. Initialise it yourself first:

  ```bash
  git init --bare -b main /srv/dcat-store.git
  sudo chown -R 65532:65532 /srv/dcat-store.git
  ```

To inspect what the container has written, from the host:

```bash
docker run --rm -v dcat-store:/repo alpine/git -C /repo log --stat main
```

**The SHACL shapes are not in the image.** They are AGPL-3.0 (see `NOTICE.md`) and the
operator mounts them read-only. Start the container without that mount and the readiness
check reports CRITICAL, `/health/ready` returns 503, and the container never becomes ready —
deliberately. A portal that silently validates nothing must not be routed traffic.

## Initial resources

A catalog that several generating systems publish into has to exist before any of them can,
and it must belong to none of them. Mount a folder of XMI resources and name it, and the
portal stores them once on startup:

```bash
docker run -d --name dcat-atlas -p 8080:8080 \
  -v dcat-store:/opt/dcat/store.git \
  -v /path/to/shapes:/opt/dcat/shapes:ro \
  -v /path/to/vocabularies:/opt/dcat/vocabularies:ro \
  -v /path/to/initial:/opt/dcat/initial:ro \
  -e INITIAL_RESOURCES_DIR=/opt/dcat/initial \
  -e PUBLIC_BASE_URL=https://data.example.de/dcat/rest \
  eclipse-fennec/dcat.atlas:latest
```

A seed file is exactly the XMI a client would `PUT` to the admin API — copy what the portal
served you, or start from the example in
[`../docs/opendata-portal-user-guide.md`](../docs/opendata-portal-user-guide.md):

```xml
<?xml version="1.0" encoding="UTF-8"?>
<dcat:Catalog xmlns:xmi="http://www.omg.org/XMI" xmlns:dcat="http://www.w3.org/ns/dcat#"
         xmi:version="2.0" about="http://dcat.atlas/catalogs/example">
  <title lang="de" value="Beispielkatalog"/>
  <description lang="de" value="Der Katalog, in den die erzeugenden Systeme veroeffentlichen"/>
  <publisher about="https://example.de/organisation/uba">
    <name lang="de" value="Umweltbundesamt"/>
  </publisher>
</dcat:Catalog>
```

What the folder does, and what it deliberately does not:

- **Seeded resources are managed by nobody.** The write is made as an anonymous caller, so
  nothing is stamped into `managedBy` and every generating system may add its own datasets
  and services to the catalog, while none of them can claim it (#57). A system that seeded
  the catalog itself would own it, and the others could not write to it at all.
- **Only what is missing is written.** A write replaces the stored resource, so re-seeding
  on every start would drop every membership the systems had published since — the catalog
  would come back empty. A seed says what the portal should *start out* holding; after that
  the portal is the truth and the file is history.
- **The whole folder is read before anything is stored**, so one unusable file seeds nothing
  rather than half of itself. There is no rollback behind that, and none is wanted: the
  create-if-absent rule means a corrected folder on the next start seeds exactly what the
  failed run did not.
- **Order is by kind, not by file name**: datasets, then dataset series, then data services,
  then catalogs, because a write naming a member that is not stored yet is refused. Within
  one kind the file names order it, which is what puts a sub-catalog before its parent.
- **`about` is required** and has to be an identity of this portal — either the stored form
  (`http://dcat.atlas/catalogs/example`) or the public one `PUBLIC_BASE_URL` serves. Without
  it a fresh id is minted, which would differ per deployment and name nothing the generating
  systems could address.
- **A named folder that is not there stops the container.** Being told to seed and silently
  not doing it is how a generating system ends up publishing against a catalog that was never
  created. Set `INITIAL_RESOURCES_HALT=false` to fail only the component instead.

Everything else about a seeded resource is ordinary: it is validated like any other write,
it is one commit in the store, and it can be edited or deleted through the API afterwards.

## Remote repositories

There are three modes, and `GIT_REMOTE` is what distinguishes the last two:

| `GIT_REPO` | `GIT_REMOTE` | repository | durability |
|---|---|---|---|
| a path (default) | empty | on the volume | durable when written; no remote |
| a path | a URL | on the volume | durable when written **and** pushed upstream |
| a URL | must be empty | in the JVM heap | durable only once pushed |

**Prefer the middle row** — `docker-compose.remote.yml` is a worked SSH example of it. It
gives up nothing: a commit is written into the volume's object database first and pushed
after, so a failed push leaves the commit durable locally and surfaces as a `503` on the
write path rather than as lost data. The remote is not a startup dependency either: an
unreachable remote at activation logs a warning, the container serves the volume as it is,
and `fetch()` retries. And nothing is in the heap, so [EU-7](../docs/emf-util-git-issues.md)
does not apply.

The third row — `GIT_REPO` pointing at a URL — is the in-memory mirror. It suits a
read-mostly consumer of a repository somebody else maintains, and it has real costs for a
writer: the whole store lives in the JVM heap and grows as commits accumulate (EU-7, still
open), an unpushed commit dies with the process, and the activation fetch is a hard
dependency, so an unreachable remote means no `GitService`, every store check CRITICAL and a
container that never becomes ready. The image sets `-XX:MaxRAMPercentage=75.0` so the heap
follows the container limit; give it a `mem_limit` you have measured.

Setting `GIT_REPO` to a URL *and* `GIT_REMOTE` is refused at activation, with a message
saying so, rather than resolved by guessing which one you meant.

The key and `known_hosts` variables are **paths to files**, not the key material or the host
keys. Mount them read-only as single files, readable by uid 65532:

```bash
DCAT_GIT_REMOTE=git@gitlab.example.de:opendata/dcat-store.git \
DCAT_SSH_KEY=$HOME/.ssh/dcat_store_ed25519 \
DCAT_KNOWN_HOSTS=$HOME/.ssh/known_hosts \
PUBLIC_BASE_URL=https://opendata.example.de/dcat/rest/ \
docker compose -f docker-compose.remote.yml up
```

The full SSH stack — Apache MINA sshd and BouncyCastle — is already in the image, so
configuring a remote needs no rebuild.

### Reading the readiness line in this mode

Readiness appends a divergence note when the branch and the remote's copy of it disagree:

```
; WARNING: the branch differs from the remote's copy (<id>): pushes are not landing, so the
  mirror is behind. The commits are durable in this repository and a later push completes them
```

The signal is trustworthy: a successful push advances the remote-tracking ref, so the note
means pushes are genuinely not landing rather than being an artefact of a stale ref. The
wording follows the mode — with a URL `GIT_REPO` it instead says the repository is held in
memory and an unpushed commit is lost on restart, which for that mode is the truth.

Measured for the on-disk-plus-mirror mode by stopping the remote: the write returned `503`,
the commit was on the volume regardless, it survived a container restart (activation logged
`Unable to fetch … serving /opt/dcat/store.git as it is on disk, fetch() retries` and served
normally), and the next successful write pushed both the backlog and itself, after which the
warning cleared.

## Probes

The image is distroless: no shell, no `curl`, no `wget`. An in-container `HEALTHCHECK` has
nothing to run, which is why the compose file does not define one. Probe over HTTP from
outside instead. Under Kubernetes these map to `httpGet` probes, which need no in-image
binary:

```yaml
livenessProbe:  { httpGet: { path: /health/live,  port: 8080 } }
readinessProbe: { httpGet: { path: /health/ready, port: 8080 } }
```

## A note on the HTTP service

`base.bndrun` sets the framework property `org.osgi.service.http.port=-1`. Do not remove it.

Felix's `JettyActivator` starts a *default* Jetty instance from framework properties in
addition to any `org.apache.felix.http~*` factory-configured instance. With the container's
port at the default 8080 the two collide, the default instance wins the bind, and the
Jakarta-RS whiteboard — which targets `(id=dcatHttp)` — ends up on a runtime nothing can
reach. The symptom is health endpoints answering 200 while every `/rest/...` path returns
404. Local development never hit this only because it uses port 8085.

`-1` makes the default instance bind no port. The `dcatHttp` factory configuration sets its
own `org.osgi.service.http.port` and is unaffected. This mirrors
`modelatlas.runtime_base.bndrun` in `model.atlas`.
