# Complete verification, benchmarks and release evidence

## Continuous tests

- Implement testable Java components using JUnit Jupiter, parameterized tests, Mockito only at integration boundaries, Maven Surefire and Failsafe. Keep algorithm tests pure and deterministic. Design dependency injection, injectable clock/random, immutable values, narrow contracts, and explicit error states.
- Require **100% first-party project-wide JaCoCo branch coverage** as the M9/M10 gate. Gate each module and aggregate unit/integration coverage, include all authored engine/API/UI Java classes and instrumented browser-driven API tests. Gate authored web code separately if introduced. JaCoCo does not count try/catch as branches, so exercise exception and recovery paths explicitly. Report instructions, lines, methods and missed branches too. Any generated/vendor-only exclusions must be documented and justified. Require meaningful assertions, avoid coverage gaming.
- Use seeded randomized tests, property/invariant checks, reference implementations or brute-force oracles, differential testing and boundary tests for algorithms. Include adversarial and worst-case datasets, empty/single/large inputs, negative or overflow values, duplicates, invalid state, parsing errors, interrupted/cancelled operations. Store minimized failing seeds.
- Run PIT mutation testing on core algorithms and critical domain rules. Investigate surviving non-equivalent mutants, document equivalent cases and avoid brittle tests.
- Integration and contract tests with Testcontainers/Compose for databases, network services, persistent journals, workers and actual process boundaries. Use isolated fixture data and scoped accounts. Test migration/schema compatibility, malformed protocols, restart, partial failures and restore.
- Run jcstress or carefully constructed barriers/latches for concurrency-sensitive structures, including race conditions, cancellation, memory visibility, duplicate requests, timeout, deadlock and ownership. Verify domain invariants after concurrent workloads.

## End-to-end and load testing

- Use real local Compose services, seeded accounts, accessible browser console and CLI/API clients. Use Playwright Java or Playwright Test for browser workflows across Chromium, Firefox and WebKit, desktop/mobile, keyboard, slow/offline/reconnect, invalid and authorized roles. Record traces and screenshots when failures occur.
- Exercise **every role and supported task** with workflow traceability, then launch five isolated concurrent role-based clients and ten concurrent clients in a Docker environment. Synchronize conflicting operations, duplicate retries and competing writes. Collect request/command IDs, logs, traces and final invariant checks. Fix every reproducible failure, add regression tests and rerun full tests.
- Separate browser multi-user acceptance from protocol/service load. Use k6 or equivalent API load generator for smoke, 5/10-user baseline, progressive stress/breakpoint, spike and soak; use dedicated Java harness for engine operations. Test only local/authorized endpoints with bounded workloads.
- Use JMH for microbenchmarks with warmup, multiple forks, representative input sizes, reproducible seeds, Blackholes where appropriate and profiling. Avoid timing dead-code-eliminated operations or comparing unequal inputs. Compare custom implementations to library/reference versions transparently. Record environment, JVM/GC/heap, allocation, operations/sec, p50/p95/p99 and asymptotic expectations. Separate microbenchmarks from end-to-end service latency.
- Docker Compose fresh build/health checks, resource bounds, restart/kill, service network faults, queue replay/backoff, crash/torn-write recovery, persistence, clean seed, image vulnerabilities, backup/restore and clean-clone setup. Test containers in a non-production environment.
- Run static analysis, formatting, dependency checks, secret scanning and applicable OWASP tests. Use harmless malformed inputs and quarantine scanner fixtures. Validate headers, scope, role permissions, abuse limits, signatures and audit integrity.
- Accessibility via axe/manual keyboard, screen readers and reduced-motion checks. Validate load/error/empty/offline states, visual regressions and relevant public documentation metadata.

## Project-specific journeys and invariants

1. Create namespace and upload/download multiple objects, verify hashes, observe dedup and version list, restore earlier version and delete with retention.
2. Run five and ten independent clients performing concurrent uploads/read/version/delete of shared objects, retry interrupted multipart uploads and test conditional versions.
3. Stop a node or corrupt a safe test chunk, simulate network partition and rejoin, verify defined availability/consistency semantics, repair replicas using Merkle comparison and recover committed data.
4. Add/remove a node, evaluate rebalancing and capacity limits, track cache/compression benchmarks, restore snapshot and audit access.

- Every committed manifest reconstructs identical bytes from verified chunks, unauthorized namespaces cannot read or deduplicate-observe private content.
- Object version commits and conditional writes are atomic according to documented policy; no stale/lost acknowledged data within declared fault assumptions.
- Reference counts/reachability and garbage collection preserve live versions, corrupt replicas are quarantined and repaired only from verified copies.

## Final evidence and acceptance

- Maintain requirement/role/task/endpoint/algorithm-to-test matrix. Record exact commands, commit, test counts, failed and repaired cases, coverage gates, meaningful mutation results, reproducible benchmark charts, performance SLO/budget rationale and actual threshold measurements.
- Use JFR or equivalent profiling and structured logs, metrics/traces for resource use, queue lag, latency, error outcomes and recovery. Distinguish measured capacity from hypothetical scale.
- M10 repeats branch, mutation, E2E, 5/10-client, load/stress, security, Docker and data-integrity checks after repairs. Deliver locally reproducible documentation, final release tag, real screenshot grid and evidence. Hosted deployment remains optional.

## Sources

- [JaCoCo coverage counters](https://www.jacoco.org/jacoco/trunk/doc/counters.html)
- [JMH source and samples](https://github.com/openjdk/jmh)
- [jcstress](https://github.com/openjdk/jcstress)
- [PIT mutation testing](https://pitest.org/)
- [Testcontainers Java](https://java.testcontainers.org/)
- [Playwright](https://playwright.dev/)
- [k6 workload scenarios](https://grafana.com/docs/k6/latest/using-k6/scenarios/)
