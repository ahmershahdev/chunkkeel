<p align="center">
  <img src="src/main/resources/static/assets/mark.svg" width="88" height="88" alt="Chunkkeel storage mark" />
</p>
<h1 align="center">Chunkkeel</h1>
<p align="center"><strong>Content-addressed object storage and integrity engine</strong></p>

Chunkkeel is a Java 21 content-addressed object storage engine prototype. It combines custom persistent B+ tree indexing, namespace-scoped deduplication, consistent-hash replica placement, and Merkle integrity verification with an authenticated browser console and Java CLI.

The coordinator stores immutable version manifests, maintains a custom persistent B+ tree metadata index and places SHA-256-addressed chunks on two to eight storage nodes. Run the nodes in the coordinator process for local development, or use the independent HTTP node processes in Docker Compose.

## Portfolio presentation

The portfolio exhibit is prepared for the next portfolio publication. Its canonical links are:

- [Project page](https://ahmershah.dev/projects/chunkkeel)
- [Captioned walkthrough](https://ahmershah.dev/projects/chunkkeel/walkthrough-720.mp4)
- [Two Replicas and a Durability Promise (engineering article)](https://ahmershah.dev/blogs/chunkkeel-two-replicas-and-a-durability-promise)
- [Chunkkeel Case Study (Building Verified Object Storage)](https://ahmershah.dev/blogs/chunkkeel-case-study-verified-object-storage)

## Capabilities

- Fixed 256 KiB or content-defined rolling chunking, namespace-scoped deduplication, verified reconstruction, Merkle roots and individual chunk proofs.
- Configurable local or network replica nodes, a consistent hash ring with 64 virtual positions per node, durable membership epochs, and two required replica writes.
- Conditional, idempotent uploads, restart-safe checksum-verified resumable parts, range downloads, expiring signed version links, version history, tombstones, restore and explicit retention pruning.
- Replica integrity inspection, bounded scheduled scrubs, corrupt-copy quarantine, repair and relocation, node outage simulation, and reachability-based garbage collection.
- Checksummed metadata snapshots with fixed-size B+ tree pages, selectable LRU/LFU metadata caching, a Bloom membership hint and commit-time invalidation.
- Authenticated browser console and Java HTTP CLI, account-scoped namespaces, operator-only node management, CSRF, nonce CSP, rate limits and bounded request sizes.
- Responsive public documentation, canonical metadata, JSON-LD, sitemap, robots policy and LLM discovery files. The configured canonical domain is `chunkkeel.ahmershah.dev`; the application runs locally for this release.

## Technology stack

| Layer | Implementation |
|---|---|
| Runtime and API | Java 21, Spring Boot 4, Spring MVC, Spring Security |
| Storage | Custom persistent B+ tree, checksummed metadata snapshots, content-addressed replica files |
| Algorithms | Consistent hashing, Merkle trees, fixed/rolling chunking, Bloom filter, LRU/LFU, Huffman |
| Interface | Server-rendered HTML, CSS, browser JavaScript, Java HTTP CLI |
| Local infrastructure | Docker Compose, one coordinator, three independent replica nodes, optional ClamAV |
| Verification | JUnit Jupiter, JaCoCo, PIT, JMH, Playwright, axe, Istanbul |

## Architecture

```mermaid
flowchart TB
    Browser[Browser console] --> API[Spring MVC / Security]
    CLI[Java CLI] --> API
    API --> Uploads[Resumable uploads]
    API --> Engine[Storage engine]
    Uploads --> Engine
    Engine --> Metadata[(Checksummed B+ tree snapshot)]
    Engine --> Cache[LRU or LFU metadata cache]
    Maintenance[Scheduled integrity scrub] --> Engine
    Engine --> Ring[Consistent hash ring]
    Engine --> Transport[Replica node transport]
    subgraph Replicas[Independent replica processes]
        Node1[keel-01]
        Node2[keel-02]
        Node3[keel-03]
    end
    Transport --> Node1
    Transport --> Node2
    Transport --> Node3
    Node1 --> Data1[(Replica files)]
    Node2 --> Data2[(Replica files)]
    Node3 --> Data3[(Replica files)]
```

Local mode runs replica storage inside one process. Compose runs the same engine with three independent, authenticated HTTP replica processes. The coordinator commits a version after two distinct replica writes succeed.

### Logical data model

```mermaid
erDiagram
    NAMESPACE ||--o{ OBJECT : owns
    OBJECT ||--|{ MANIFEST : retains
    MANIFEST ||--o{ CHUNK_REFERENCE : orders
    CHUNK ||--o{ CHUNK_REFERENCE : referenced_by
    CHUNK ||--o{ REPLICA : stored_as
    NODE ||--o{ REPLICA : holds
    MANIFEST {
        long version
        uuid operation
        timestamp created
        long size
        string sha256
        string merkleRoot
        boolean deleted
        long restoredFrom
    }
    CHUNK_REFERENCE {
        string chunkId
        int size
    }
```

The data model describes namespace-scoped metadata and replica files. Object histories and ordered chunk references are persisted in a checksummed binary snapshot rather than a relational database. See the [complete architecture, UML and commit sequence](docs/ARCHITECTURE.md) and [algorithm contracts](docs/ALGORITHMS.md).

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

Build the executable JAR with `bash ./mvnw package` (`./mvnw.cmd package` on Windows). Supply `CHUNKKEEL_URL`, `CHUNKKEEL_USER` and `CHUNKKEEL_PASSWORD` through the environment. The CLI defaults to loopback and user `operator`.

```bash
java -jar target/chunkkeel-0.1.1.jar --cli help
java -jar target/chunkkeel-0.1.1.jar --cli overview
java -jar target/chunkkeel-0.1.1.jar --cli upload ./report.pdf report.pdf 0
java -jar target/chunkkeel-0.1.1.jar --cli versions report.pdf
java -jar target/chunkkeel-0.1.1.jar --cli download report.pdf ./verified-report.pdf 1
```

The expected version is 0 for a new object and the latest version number for a replacement, delete or restore. Reuse the printed operation UUID when retrying an ambiguous mutation. Downloads verify the advertised SHA-256 and refuse to overwrite an existing output file.

## Configuration

| Variable | Default / role |
|---|---|
| `CHUNKKEEL_ADMIN_PASSWORD` | Required, operator password (14–72 UTF-8 bytes) |
| `CHUNKKEEL_CLIENT_PASSWORD` | Optional client password (14–72 UTF-8 bytes) |
| `CHUNKKEEL_BLOCKED_ADDRESSES` | Optional comma-separated IPv4/IPv6 addresses or CIDR ranges to deny before authentication |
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
| `CHUNKKEEL_HOST_PORT` | `8080`, Compose loopback host port |
| `CHUNKKEEL_NODE_TOKEN` | Required for remote nodes, same random token across the private cluster |
| `CHUNKKEEL_NODE_BIND` / `CHUNKKEEL_NODE_PORT` | `127.0.0.1` / `9090` for `--node` processes |
| `CHUNKKEEL_NODE_DATA` | `./data/node` for an independent node |

## Verification

The verified local releases and milestone acceptance run recorded the following results. Both branch gates cover all measured decision outcomes in the authored application code.

| Verified gate | Result |
|---|---:|
| Java branch coverage | **100% (1,380 / 1,380)** |
| Browser JavaScript branch coverage | **100% (258 / 258)** |
| JUnit tests | 69 passed |
| Core algorithm mutation detection | 409 / 413 (99.03%) |
| JMH benchmark configurations | 28 completed |
| Additional node-count/size workloads | 9 verified |
| Concurrent client lifecycles | 5 / 5 and 10 / 10 |
| Restored Compose backup | 30 / 30 retained versions verified |

[Release evidence and raw reports](docs/verification/release-summary.json) · [Full quality report](docs/QUALITY.md) · [Benchmark chart](docs/benchmarks/full.png)

The [milestone acceptance matrix](docs/MILESTONE-ACCEPTANCE.md) and [additional workload measurements](docs/benchmarks/milestone-experiment.json) record the issue-by-issue verification for the 0.1.1 patch release, including configured address blocking, independent replica identity validation, and measured workload and recovery experiments.

```bash
bash ./mvnw verify
```

JUnit covers reference-oracle algorithm checks, exact reconstruction, cache invalidation, metadata restart and corruption detection, concurrent conditional writes, HTTP node failures and authenticated API workflows. JaCoCo writes reports to `target/site/jacoco/`. The strict verification profile requires 100% branch coverage across authored Java classes. `npm run test:coverage` independently gates every instrumented branch of the authored console script.

The local verification runs include independent Docker API clients, a ten-writer race, replica recovery after stopping a node, and browser workflows. [Verification evidence](docs/QUALITY.md) includes measured results and local release checks.

On Windows, run `.\scripts\benchmark.ps1 -Smoke` for a short JMH run or omit `-Smoke` for the configured multi-fork benchmarks. It writes raw JSON to `target/benchmark-results.json`.

For browser verification against a dedicated loopback instance, run `npm ci`, `npx playwright install chromium firefox webkit`, then `npm run test:browser` with `CHUNKKEEL_PASSWORD` and optional `CHUNKKEEL_URL` configured. The test creates synthetic fixtures and verifies responsive layouts, resumable transfer, downloaded bytes, and accessibility with axe.

For a complete branch coverage check, run `./mvnw.cmd -Prelease-verification clean verify` (or `bash ./mvnw -Prelease-verification clean verify`) and `npm run test:coverage`. Istanbul instruments the actual console script in Chromium with controlled API fixtures, including failure and race scenarios. Set `CHUNKKEEL_BRANCH_COVERAGE=true` on real-browser verification to collect additional end-to-end branch evidence.

## Interface screenshots

The screenshots show the running application with synthetic storage fixtures.

| Public landing page | Storage overview |
|---|---|
| ![Chunkkeel desktop landing page with content-addressed storage diagram](docs/screenshots/home-desktop.png) | ![Storage console with verified capacity and object version metrics](docs/screenshots/console-desktop.png) |
| **Replica topology** | **Dark appearance** |
| ![Replica health, placement and repair operations in the storage console](docs/screenshots/replicas-desktop.png) | ![Chunkkeel storage console in dark appearance](docs/screenshots/console-dark.png) |

[Mobile landing](docs/screenshots/home-mobile.png) · [Mobile console](docs/screenshots/console-mobile.png) · [Tablet layout](docs/screenshots/console-tablet.png) · [Mobile replica health](docs/screenshots/replicas-mobile.png) · [Resumable upload](docs/screenshots/upload-mobile.png)

## Engineering documentation

- [Architecture and data model](docs/ARCHITECTURE.md)
- [HTTP API](docs/API.md)
- [Algorithms and complexity](docs/ALGORITHMS.md)
- [Security engineering](docs/SECURITY-ENGINEERING.md)
- [Quality and verification](docs/QUALITY.md)
- [Product design](docs/DESIGN.md)
- [Delivery roadmap](docs/ROADMAP.md)
- [Milestone acceptance and traceability](docs/MILESTONE-ACCEPTANCE.md)
- [Engineering wiki](https://github.com/ahmershahdev/chunkkeel/wiki)
- [LLM discovery index](llms.txt) and [complete machine-readable reference](llms-full.txt)

The implementation uses one coordinator and a bounded metadata snapshot. It supports independent node processes, but multi-coordinator consensus and production-grade disaster recovery remain outside this prototype. Keep the data directories private, use HTTPS for any non-local service, and make consistent offline backups of all four volumes.

## Contributing

[Contributing](CONTRIBUTING.md) · [Code of conduct](CODE_OF_CONDUCT.md) · [Security policy](SECURITY.md) · [Apache-2.0](LICENSE)
