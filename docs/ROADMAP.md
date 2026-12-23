# Chunkkeel delivery roadmap

## Current implementation

The repository contains a runnable Java 21 engine, browser console, CLI, protected HTTP API and optional independent replica servers. The [acceptance matrix](MILESTONE-ACCEPTANCE.md) maps every original work item to its verified implementation and evidence.

| Milestone | Current implementation |
|---|---|
| M1–M2 | Java 21 Maven foundation, scoped domain and API contracts, documented architecture, security controls, address bans, local Compose configuration and verified tests. |
| M3 | Fixed and rolling chunking, content identity, reconstruction, durable B+ tree page topology with split/merge, LRU/LFU and measured Bloom membership accuracy. |
| M4–M5 | Distinct normalized replica origins, consistent placement, persisted membership epoch, node capacity, two replica writes, version commits, Merkle proofs, bounded scrubs, quarantine, deadline, kill/partition and repair evidence. |
| M6 | Scoped accounts, lifecycle API, durable resumable uploads, optional scanner protocol, signed version links, CLI, range downloads and interactive console. |
| M7 | Verified relocation, explicit retention pruning, reachability collection, measured Huffman/Deflate and nine node-count/object-size workload configurations alongside the full JMH suite. |
| M8 | Responsive original interface, themes, security headers, CSP nonce, CSRF, address blocks, limits, caching, public discoverability, a scoped security control matrix and operational recovery runbook. |
| M9 | Local acceptance gates passed: 69 Java tests, 1,380/1,380 Java branches, 258/258 console branches, 409/413 detected core algorithm mutations in the original full run, actual mixed-role five- and ten-client full lifecycles, a ten-writer conditional race, both roles in Chromium/Firefox/WebKit, bounded load/spike/soak and all 28 JMH configurations. See [quality evidence](QUALITY.md). |
| M10 | The [versioned releases](https://github.com/ahmershahdev/chunkkeel/releases) and [engineering wiki](https://github.com/ahmershahdev/chunkkeel/wiki) accompany the local project, with strict coverage gates, clean-source verification, Compose image, dependency SBOM, security scans, benchmarks, diagrams, guides and screenshots. The 0.1.1 follow-up records the additional milestone acceptance. Hosted deployment is outside the local scope. |

The ten milestones define the verified local prototype. [Recorded results](verification/milestone-acceptance.json) supplement the original release verification, and the acceptance matrix describes the boundaries of the delivered features.

## M1 - Domain requirements, algorithms and OOP architecture

### Define system requirements, DSA contracts and user journeys

Map roles and workflows, research domain algorithms and original visualizations, document functional scope, data sources/licenses, security threat boundaries, invariants, algorithm complexity, edge cases, reference oracles and acceptance targets.

### Establish Java modular architecture and development foundation

Plan packages/classes, value objects, interfaces and module boundaries, class/ERD/Mermaid diagrams, Java 21 Maven wrapper/toolchain or Docker profile, repo conventions, CI build/test/lint and reproducible seeds.

**Exit criteria:** Both workstreams have accepted deliverables, applicable tests and evidence. Update relevant ADRs, complexity contracts, security requirements and test traceability.

## M2 - Java platform, secure API and test foundations

### Build domain contracts and Java infrastructure

Set up Maven modules, typed configuration, Java domain abstractions, dependency injection where useful, error/result model, fixtures, test harness, JUnit/Failsafe/JaCoCo baseline and JMH module. Set up local Compose and health endpoints.

### Implement security and authorization baseline

Spring security identity/session/role scope, verified emails where accounts exist, strong hashing, CSRF/CSP nonce, input/projection validation, rate limiting, bans, audit, safe secrets, file quarantine and signature/integrity helpers where needed. Include role denial and malformed input regression tests.

**Exit criteria:** Both workstreams have accepted deliverables, applicable tests and evidence. Update relevant ADRs, complexity contracts, security requirements and test traceability.

## M3 - File chunking, reconstruction and custom indexing

### Chunking and content-addressed storage

Implement streaming fixed-size and optional rolling-hash content-defined chunking, SHA-256 identities (standard crypto), collision-aware byte verification, chunk reconstruction, reference metadata and bounded buffers. Test large, empty and corrupt objects.

### Persistent B+ tree and cache primitives

Implement custom page-oriented B+ tree with split/merge, range scan, serialization and reference-map oracle. Implement LRU/LFU and optional Bloom filter with measured false positives. Specify crash behavior and immutable metadata boundaries.

**Exit criteria:** Both workstreams have accepted deliverables, applicable tests and evidence. Update relevant ADRs, complexity contracts, security requirements and test traceability.

## M4 - Multi-node placement and replication

### Node protocol and consistent hash ring

Implement storage node protocol, membership epoch, custom consistent hash ring/virtual nodes, deterministic replica placement with failure-domain rules, capacity and health probes. Test distribution and movement on join/leave.

### Versioned object commits and replication

Implement chunk transport with checksum, idempotent replica writes, versioned manifests, coordinator commit protocol, documented read/write acknowledgment semantics and conditional update. Test partial retries and duplicate writes.

**Exit criteria:** Both workstreams have accepted deliverables, applicable tests and evidence. Update relevant ADRs, complexity contracts, security requirements and test traceability.

## M5 - Failure recovery, integrity and consistency

### Merkle integrity and anti-entropy repair

Implement Merkle tree over verified object/chunk state, compare replica state, detect corruption, quarantine, repair and schedule bounded background scrubs. Verify proof/reference behavior and no repair from untrusted content.

### Failure simulation and recovery guarantees

Use local node/network failure fixtures, process kill, timeout, partition and stale membership epochs. Define availability/consistency policy under faults; reject unsafe commits, recover manifest snapshots and reconcile reference metadata.

**Exit criteria:** Both workstreams have accepted deliverables, applicable tests and evidence. Update relevant ADRs, complexity contracts, security requirements and test traceability.

## M6 - Storage API, permissions and operations

### Object/version lifecycle and secure transfer

Implement namespaces, multipart resumable upload, download/range, list/pagination, immutable version history, conditional put/delete, authorized restore, quota and retention. Safe scanner quarantine and signed scoped access.

### Operational topology and client console

Spring Boot REST/CLI and browser console for upload progress, object history, replica health, capacity, repair/GC actions, audit and metrics. Accessible error/retry/offline and scoped operator permissions.

**Exit criteria:** Both workstreams have accepted deliverables, applicable tests and evidence. Update relevant ADRs, complexity contracts, security requirements and test traceability.

## M7 - Rebalancing, compaction and benchmark engineering

### Rebalance, safe garbage collection and compression

Implement bounded replica relocation on membership changes, reference/reachability verification, version retention and crash-safe garbage collection. Evaluate Huffman compression against standard library baseline if useful; keep encryption from vetted library.

### JMH and distributed workload experiments

Benchmark B+ tree, hash ring, chunking, Merkle updates, caches and compression. Measure throughput, latency, memory, dedup ratio and replica repair time across object sizes, node counts and simulated failures. Optimize only measured bottlenecks.

**Exit criteria:** Both workstreams have accepted deliverables, applicable tests and evidence. Update relevant ADRs, complexity contracts, security requirements and test traceability.

## M8 - Security, reliability and product polish

### Complete original interface and discoverability

Finish useful console/CLI flows, responsive accessible charts/tables and algorithm visualization, empty/error/offline/reconnect, themes, restrained motion, performance/caching/invalidation, 404 and SEO for public documentation, llms files, UI acceptance tests.

### Threat model and operational resilience

Execute Java/ASVS control matrix, race/replay, overflow, resource limits, SSRF/injection, unauthorized access, malformed uploads/ClamAV and supply-chain scans. Implement logging, metrics, recovery, backups, retention, runbooks and incident drills.

**Exit criteria:** Both workstreams have accepted deliverables, applicable tests and evidence. Update relevant ADRs, complexity contracts, security requirements and test traceability.

## M9 - Correctness, concurrency, coverage and stress testing

### 100% branch coverage and algorithm validation

Gate each Java module and aggregate JaCoCo at 100% first-party branch coverage. Include exception paths, JUnit/property/differential oracles, mutation and jcstress/barrier tests, contract/integration and Playwright cross-browser E2E. Map every supported task and role to tests, repair regressions and rerun.

### Multi-client Docker smoke, stress and benchmarks

Use 5 then 10 independent concurrent clients across every task/role, synchronize competing operations, fail/restart nodes, exercise retries and verify state invariants. Run Docker/Testcontainers, k6 smoke/load/stress/spike/soak and JMH suite, record latency/resource limits, fix failures and rerun.

**Exit criteria:** Both workstreams have accepted deliverables, applicable tests and evidence. Every role/task is covered and the required coverage/concurrency/benchmark gates pass after defect repair.

## M10 - Release proof, benchmark showcase and wiki

### Final clean-clone and release validation

Reproduce build and local Compose, rerun full coverage, mutations, concurrency, E2E, 5/10-client, security, Docker, stress and benchmarks. Record real reports, environment, limitations, audit, recovery, SBOM and version tag after passing gates. Hosted deployment optional.

### Final documentation and portfolio presentation

Create original logo, final Mermaid architecture, logical ERD and UML/class diagrams, tech stack, accurate complexity tables, benchmark plots, usage/demo/CLI/API guides, screenshots in consistent 2x2 or 3x3 grid, updated public llms and GitHub wiki/sidebar. Verify all links and actual evidence.

**Exit criteria:** Both workstreams have accepted deliverables, applicable tests and evidence. Final release artifacts and documentation match actual measured implementation.
