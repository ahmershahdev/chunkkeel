# Chunkkeel

![Chunkkeel, content-addressed object storage](src/main/resources/static/assets/social.png)

Chunkkeel is a Java 21 object storage prototype that makes content identity, deduplication, replica placement and integrity recovery observable through a browser console and command-line client.

The coordinator stores immutable version manifests, maintains a custom persistent B+ tree metadata index and places SHA-256-addressed chunks on two to eight storage nodes. Run the nodes in the coordinator process for local development, or use the independent HTTP node processes in Docker Compose.

## Capabilities

- Fixed 256 KiB or content-defined rolling chunking, namespace-scoped deduplication, verified reconstruction, Merkle roots and individual chunk proofs.
- Configurable local or network replica nodes, a consistent hash ring with 64 virtual positions per node, durable membership epochs, and two required replica writes.
- Conditional, idempotent uploads, restart-safe checksum-verified resumable parts, range downloads, expiring signed version links, version history, tombstones, restore and explicit retention pruning.
- Replica integrity inspection, bounded scheduled scrubs, corrupt-copy quarantine, repair and relocation, node outage simulation, and reachability-based garbage collection.
- Checksummed metadata snapshots with fixed-size B+ tree pages, selectable LRU/LFU metadata caching, a Bloom membership hint and commit-time invalidation.
- Authenticated browser console and Java HTTP CLI, account-scoped namespaces, operator-only node management, CSRF, nonce CSP, rate limits and bounded request sizes.
- Responsive public documentation, canonical metadata, JSON-LD, sitemap, robots policy and LLM discovery files for `chunkkeel.ahmershah.dev`.

## Quick start

Requirements are **Java 21** and a terminal. The included Maven Wrapper downloads Maven 3.9.9 on first run.

### Windows PowerShell

```powershell
.\scripts\start-local.ps1
```

The script listens on `127.0.0.1:8080`, creates an operator credential encrypted for the current Windows user under `.local/`, and prints its location. To retrieve that credential for local sign-in or CLI use, run the following in your own terminal.

```powershell
$credential = Import-Clixml .local\operator.credential.xml
$credential.GetNetworkCredential().Password
```

Sign in at <http://127.0.0.1:8080/console> as `operator`.

### Linux/macOS or manual setup

Supply a unique strong operator password through the environment. An optional, separate client password enables the `client` account and namespace.

```bash
read -rsp 'Operator password (14–72 UTF-8 bytes): ' CHUNKKEEL_ADMIN_PASSWORD
export CHUNKKEEL_ADMIN_PASSWORD
bash ./mvnw verify
bash ./mvnw spring-boot:run
```

Open <http://127.0.0.1:8080/> for the public site, and `/console` for the storage workspace. Upload any authorized file of up to 64 MiB. Open its version history to download, replace, restore, delete or prune older versions.

### Independent node processes with Docker Compose

Set `CHUNKKEEL_ADMIN_PASSWORD` and a random `CHUNKKEEL_NODE_TOKEN` (32–128 URL-safe characters) in your environment or your ignored `.env` file. See `.env.example` for the variable names. Start the coordinator and the three storage nodes.

```bash
docker compose up --build -d
docker compose ps
```

The management port is bound to loopback. Node ports are reachable only from the private Compose replica network. Four named volumes retain metadata and replica data across restarts. Use `docker compose stop` to stop services while preserving volumes.

## Command-line client

Build the executable JAR with `bash ./mvnw package` (`mvnw.cmd package` on Windows). Supply `CHUNKKEEL_URL`, `CHUNKKEEL_USER` and `CHUNKKEEL_PASSWORD` through the environment. The CLI defaults to loopback and user `operator`.

```bash
java -jar target/chunkkeel-0.1.0.jar --cli help
java -jar target/chunkkeel-0.1.0.jar --cli overview
java -jar target/chunkkeel-0.1.0.jar --cli upload ./report.pdf report.pdf 0
java -jar target/chunkkeel-0.1.0.jar --cli versions report.pdf
java -jar target/chunkkeel-0.1.0.jar --cli download report.pdf ./verified-report.pdf 1
```

The expected version is 0 for a new object and the latest version number for a replacement, delete or restore. Reuse the printed operation UUID when retrying an ambiguous mutation. Downloads verify the advertised SHA-256 and refuse to overwrite an existing output file.

## Configuration

| Variable | Default / role |
|---|---|
| `CHUNKKEEL_ADMIN_PASSWORD` | Required, operator password (14–72 UTF-8 bytes) |
| `CHUNKKEEL_CLIENT_PASSWORD` | Optional client password (14–72 UTF-8 bytes) |
| `CHUNKKEEL_BIND` | `127.0.0.1` |
| `CHUNKKEEL_PORT` | `8080` |
| `CHUNKKEEL_DATA` | `./data` (private coordinator data directory) |
| `CHUNKKEEL_SECURE_COOKIES` | `false` locally. Set `true` behind HTTPS |
| `CHUNKKEEL_NODE_URLS` | Empty for local storage. Two to eight distinct HTTP(S) origins for remote nodes |
| `CHUNKKEEL_LOCAL_NODE_COUNT` | `3`, range 2–8 |
| `CHUNKKEEL_CHUNKING` | `fixed` or `rolling` |
| `CHUNKKEEL_CACHE_POLICY` | `lru` or `lfu` |
| `CHUNKKEEL_SCRUB_ENABLED` | `true` |
| `CHUNKKEEL_SCRUB_INTERVAL_MS` / `CHUNKKEEL_SCRUB_BATCH` | `60000` / `16` chunks per scheduled batch |
| `CHUNKKEEL_SCANNER_HOST` / `CHUNKKEEL_SCANNER_PORT` | Optional trusted ClamAV clamd service / `3310`; fail closed when configured |
| `CHUNKKEEL_NODE_TOKEN` | Required for remote nodes, same random token across the private cluster |
| `CHUNKKEEL_NODE_BIND` / `CHUNKKEEL_NODE_PORT` | `127.0.0.1` / `9090` for `--node` processes |
| `CHUNKKEEL_NODE_DATA` | `./data/node` for an independent node |

## Verification

```bash
bash ./mvnw verify
```

JUnit covers reference-oracle algorithm checks, exact reconstruction, cache invalidation, metadata restart and corruption detection, concurrent conditional writes, HTTP node failures and authenticated API workflows. JaCoCo writes reports to `target/site/jacoco/`. The strict verification profile requires 100% branch coverage across authored Java classes. `npm run test:coverage` independently gates every instrumented branch of the authored console script.

The local verification runs include independent Docker API clients, a ten-writer race, replica recovery after stopping a node, and browser workflows. [Verification evidence](docs/QUALITY.md) includes measured results and local release checks.

On Windows, run `.\scripts\benchmark.ps1 -Smoke` for a short JMH run or omit `-Smoke` for the configured multi-fork benchmarks. It writes raw JSON to `target/benchmark-results.json`.

For browser verification against a dedicated loopback instance, run `npm ci`, `npx playwright install chromium firefox webkit`, then `npm run test:browser` with `CHUNKKEEL_PASSWORD` and optional `CHUNKKEEL_URL` configured. The test creates synthetic fixtures and verifies responsive layouts, resumable transfer, downloaded bytes, and accessibility with axe.

For a complete branch coverage check, run `mvnw.cmd -Prelease-verification verify` (or `bash ./mvnw -Prelease-verification verify`) and `npm run test:coverage`. Istanbul instruments the actual console script in Chromium with controlled API fixtures, including failure and race scenarios. Set `CHUNKKEEL_BRANCH_COVERAGE=true` on real-browser verification to collect additional end-to-end branch evidence.

## Interface screenshots

Captured from the running application with synthetic test files. The console's displayed metrics are actual engine results for those fixtures.

| Landing page | Storage console |
|---|---|
| ![Desktop Chunkkeel landing page and manifest replica diagram](docs/screenshots/home-desktop.png) | ![Desktop storage overview and object listing](docs/screenshots/console-desktop.png) |
| ![Mobile Chunkkeel landing page](docs/screenshots/home-mobile.png) | ![Mobile storage overview with compact navigation and capacity metrics](docs/screenshots/console-mobile.png) |

[Dark appearance](docs/screenshots/console-dark.png) · [Tablet](docs/screenshots/console-tablet.png) · [Replica topology](docs/screenshots/replicas-desktop.png) · [Mobile objects](docs/screenshots/objects-mobile.png) · [Mobile replica health](docs/screenshots/replicas-mobile.png) · [Replacement upload](docs/screenshots/upload-mobile.png) · [Merkle proof](docs/screenshots/version-mobile.png)

## Engineering documentation

- [Architecture and data model](docs/ARCHITECTURE.md)
- [HTTP API](docs/API.md)
- [Algorithms and complexity](docs/ALGORITHMS.md)
- [Security engineering](docs/SECURITY-ENGINEERING.md)
- [Quality and verification](docs/QUALITY.md)
- [Product design](docs/DESIGN.md)
- [Delivery roadmap](docs/ROADMAP.md)
- [Wiki source](docs/wiki/README.md)

The implementation uses one coordinator and a bounded metadata snapshot. It supports independent node processes, but multi-coordinator consensus and production-grade disaster recovery remain outside this prototype. Keep the data directories private, use HTTPS for any non-local service, and make consistent offline backups of all four volumes.

## Contributing

[Contributing](CONTRIBUTING.md) · [Code of conduct](CODE_OF_CONDUCT.md) · [Security policy](SECURITY.md) · [Apache-2.0](LICENSE)
