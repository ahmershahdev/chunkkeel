# Milestone acceptance and traceability

The delivery scope is the local Java storage prototype with an authenticated browser console, CLI, and independent replica processes. The requirements use the declared single-coordinator consistency model and node-process failure domains. This record connects the original GitHub work items to implementation, reproducible checks, and measured evidence.

## M1 — Domain requirements and architecture

| Issue | Acceptance evidence |
|---|---|
| [#1](https://github.com/ahmershahdev/chunkkeel/issues/1) | The [architecture](ARCHITECTURE.md), [algorithm contracts](ALGORITHMS.md), [security model](SECURITY-ENGINEERING.md), and [design](DESIGN.md) specify the two roles, workflows, data and trust boundaries, reference oracles, limits, and original interface. Test objects are synthetic, reproducibly seeded where appropriate. The project uses Apache-2.0 and bundles the font licenses alongside the original visual assets. |
| [#2](https://github.com/ahmershahdev/chunkkeel/issues/2) | The Java 21 Maven Wrapper builds a single modular-monolith artifact, with framework-independent engine packages and HTTP adapters. The architecture includes a logical ERD, Mermaid flowchart, class diagram, and commit sequence. The repository checks enforce Java and browser branch coverage, integration and cross-browser tests, and the SonarCloud quality gate. |

## M2 — Java platform and secure API foundations

| Issue | Acceptance evidence |
|---|---|
| [#3](https://github.com/ahmershahdev/chunkkeel/issues/3) | `StorageEngine`, `Manifest`, `ReplicaNode`, `EngineException`, and the Spring configuration define typed domain and integration boundaries. The single Maven artifact configures JUnit Jupiter, Surefire unit tests, Failsafe HTTP/process/replica/scanner integration tests, merged JaCoCo execution data, PIT, and a dedicated JMH test-source harness. The local Compose topology and health probes were built and run. |
| [#4](https://github.com/ahmershahdev/chunkkeel/issues/4) | `SecurityConfig`, `RequestProtectionFilter`, `RateLimiterTest`, `HttpIntegrationTest`, `SignedDownloadsTest`, and `UploadScannerTest` verify fixed configured accounts, role scope, BCrypt, rotated sessions, CSRF, CSP nonces, bounded request windows, configured CIDR blocks, audit, scoped signed links, and file validation. This local configuration has no self-service registration or email identity lifecycle. |

## M3 — Chunking and indexing

| Issue | Acceptance evidence |
|---|---|
| [#5](https://github.com/ahmershahdev/chunkkeel/issues/5) | `AlgorithmsTest`, `PersistentAlgorithmsTest`, `StorageEngineTest`, and `ReplicaValidationTest` cover fixed and rolling chunking, exact byte reconstruction, empty and oversized objects, namespace-scoped content identity, deduplication, malformed metadata, and collision detection. The 64 MiB object bound and verified download memory limit are documented. |
| [#6](https://github.com/ahmershahdev/chunkkeel/issues/6) | `BPlusTree`, `MetadataStore`, `LruCache`, `LfuCache`, and `BloomFilter` use reference-map/differential tests, persisted page restore, migration, invalidation, and corruption handling. The [milestone experiment](benchmarks/milestone-experiment.json) tested 2,000 inserted Bloom keys and 20,000 absent keys, recording 23 false positives (0.115%) and zero false negatives. |

## M4 — Placement and replication

| Issue | Acceptance evidence |
|---|---|
| [#7](https://github.com/ahmershahdev/chunkkeel/issues/7) | Replica placement uses 64 virtual positions per node and two distinct node-process failure domains. Canonical HTTP origins prevent case, default-port and trailing-slash aliases from counting as independent replicas. The seeded placement experiment records distribution and movement on join/leave for 10,000 keys, and network integration covers protocol authentication, capacity, health, and membership. |
| [#8](https://github.com/ahmershahdev/chunkkeel/issues/8) | `RemoteNodeTest`, `StorageEngineTest`, `MetadataValidationTest`, and `UploadSessionsTest` verify checksum-bound transport, immutable manifests, conditional commits, retry/replay, two-replica acknowledgment, and restart-safe staged parts. The [commit sequence](ARCHITECTURE.md#consistency-and-recovery) defines publication and failure guarantees. |

## M5 — Integrity and recovery

| Issue | Acceptance evidence |
|---|---|
| [#9](https://github.com/ahmershahdev/chunkkeel/issues/9) | `MerkleTree`, incremental proofs, replica inventories, bounded scrub, and repair are exercised by `PersistentAlgorithmsTest`, `StorageEngineTest`, and `ReplicaValidationTest`. Invalid copies move to quarantine and repair requires verified source bytes. |
| [#10](https://github.com/ahmershahdev/chunkkeel/issues/10) | `RemoteNodeTest` verifies a real stalled HTTP replica deadline. The [fault drill](verification/milestone-acceptance.json) kills and restarts an isolated replica process, disconnects and rejoins a second network replica, verifies retained bytes, repairs degradation, and checks version history. Earlier recovery evidence also verifies stale epochs, exclusive process locks, corrupt snapshots, and independent offline backup restoration. |

## M6 — Storage API and console

| Issue | Acceptance evidence |
|---|---|
| [#11](https://github.com/ahmershahdev/chunkkeel/issues/11) | `HttpIntegrationTest`, `StorageControllerTest`, `UploadSessionsTest`, `SignedDownloadsTest`, and `StorageEngineTest` verify namespace ownership, resumable uploads, range and full downloads, version history, pagination, conditional operations, deletion/restore, retention/quota, and scanner verdicts. The [HTTP API](API.md) describes the contract and error semantics. |
| [#12](https://github.com/ahmershahdev/chunkkeel/issues/12) | The CLI test exercises actual HTTP lifecycle and integrity checks. The browser suite verifies both roles in Chromium, Firefox and WebKit, including operator membership, repair, scrub, collection, and diagnostics. The responsive console reports upload progress, object/version history, replica topology, capacity, cache and proof information. |

## M7 — Relocation, garbage collection and experiments

| Issue | Acceptance evidence |
|---|---|
| [#13](https://github.com/ahmershahdev/chunkkeel/issues/13) | Membership changes are reconciled by verified repair and bounded scrub. `StorageEngineTest` demonstrates reachability-safe collection, retention, crash recovery, and preserving extra copies when target repair cannot be confirmed. The [compression measurements](benchmarks/milestone-experiment.json) compare bounded Huffman and Deflate on 256 KiB repeated and seeded random inputs. Replica storage retains the original bytes. |
| [#14](https://github.com/ahmershahdev/chunkkeel/issues/14) | The [full JMH suite](benchmarks/full.json) records 28 configurations across 14 methods. The new [workload experiment](benchmarks/milestone-experiment.json) covers 16 KiB, 256 KiB, and 1 MiB objects with 2, 3, and 4 node stores, recording upload/download throughput, P50/P95 latency, thread allocation, sampled heap, logical/unique/physical bytes, fault repair time, and verified reconstruction. The Compose fault drill measures independent network-process recovery. |

## M8 — Security, reliability and polish

| Issue | Acceptance evidence |
|---|---|
| [#15](https://github.com/ahmershahdev/chunkkeel/issues/15) | The original responsive interface, branding, storage visualizations, proof dialogs, keyboard navigation, themes, loading/empty/error/offline states, caching, accessible 404, canonical metadata, JSON-LD, robots, sitemap and LLM discovery are implemented and covered by the browser and HTTP checks. The [readme screenshots](../README.md#interface-screenshots) show the running application. |
| [#16](https://github.com/ahmershahdev/chunkkeel/issues/16) | The [scoped ASVS control matrix](SECURITY-ENGINEERING.md#applicable-security-control-matrix) maps the local release threat boundaries to actual tests and dependency evidence. The [recovery runbook](ARCHITECTURE.md#incident-and-recovery-runbook), previous independent restore and new process-kill/partition drill demonstrate operational recovery. |

## M9 and M10 — Verification and release

The original [v0.1.0 verification](verification/release-summary.json) recorded 100% Java and JavaScript branch coverage, mutation detection, multi-client workflows, full JMH, role-specific browser journeys, and an independent Compose restore. The [follow-up acceptance evidence](verification/milestone-acceptance.json) records the additional gap-closure tests, workload measurements and fault drill. The [GitHub release](https://github.com/ahmershahdev/chunkkeel/releases) and [engineering wiki](https://github.com/ahmershahdev/chunkkeel/wiki) carry the verified local project and versioned artifacts.

## Reproduce the additional experiments

Run the strict branch checks and direct engine experiment using Java 21:

```powershell
.\mvnw.cmd -Prelease-verification clean verify
.\scripts\milestone-experiment.ps1
npm run test:coverage
```

The engine experiment writes new synthetic data beneath `.local/milestone-experiment/` and emits JSON observations. The six upload and six download samples per configuration provide descriptive measurements. Thread allocation includes setup and measured operations, and sampled JVM heap usage is shared by sequential trial configurations.

For the real network fault drill, start a new Compose project named `chunkkeel-milestone-<unique-id>` with dedicated test credentials and a free loopback host port. Set `CHUNKKEEL_SCRUB_ENABLED=false` for this isolated fixture to measure explicit repair without the scheduled scrub healing the fault first. Set `CHUNKKEEL_URL` and `CHUNKKEEL_PASSWORD` to the test coordinator, then run:

```bash
python scripts/fault-drill.py --project chunkkeel-milestone-example
```

The harness verifies the Compose labels and loopback port before manipulating replica containers. It stops or disconnects only replica containers belonging to the named test project, rejoins each replica, and verifies the generated object bytes and version history. Stop the test stack after verification.
