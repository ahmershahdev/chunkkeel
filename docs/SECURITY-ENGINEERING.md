# Security engineering and threat model

## Current security controls

- Spring Security uses BCrypt with cost 12, environment-configured credentials, form login with session rotation, HTTP Basic for CLI, cookie-only sessions, HTTP-only and SameSite Strict cookies, and default CSRF verification for all mutations. HTTPS deployments must set secure cookies and terminate TLS at a trusted proxy or the service.
- Each authenticated account owns its namespace. All API operations derive namespace from the verified principal, and node-state simulation requires the operator role. Filesystem names and content identifiers are validated. The storage engine uses typed records and file snapshots, so there are no SQL queries or user-controlled query strings interpreted by a database.
- A fresh cryptographic CSP nonce is generated for each request. Script execution requires that nonce and styles, connections, images and fonts are constrained to the origin. Spring Security provides frame, content-type and HTTPS HSTS protections. Cross-origin access is not enabled. Private pages and API responses use `no-store` and `X-Robots-Tag: noindex`.
- Public assets and discovery files are revalidated using HTTP ETags and Last-Modified where available. Cache keys in the engine include the namespace. Durable metadata mutation invalidates its selected LRU or LFU entry before the monitor is released.
- The multipart servlet configuration derives its 64 MiB file cap from the engine's object-size constant, permits up to 1 MiB of form overhead, and spools multipart data directly to disk. The integration test checks all three limits. Staged uploads also enforce the object limit and per-namespace session bounds.
- Per-IP bounded windows protect login, Basic authentication, API operations, expensive integrity overview and writes. The HTTP server limits threads, connections, queue size and request size. Limits are local to this coordinator. Deploy a trusted ingress for shared IP handling, global abuse controls and TLS.
- An operator can configure `CHUNKKEEL_BLOCKED_ADDRESSES` with comma-separated IPv4/IPv6 addresses or CIDR ranges. The filter denies matching connections before authentication and verifies the actual servlet connection address. Forwarded headers supplied by a client cannot override the block decision.
- Object transfers are opaque binary data, never executable or rendered inline. Downloads are attachments with verified SHA-256. Filenames, path components and IDs are allowlisted. The independent node protocol validates a configured random bearer token in constant time and validates every uploaded chunk's content identity.
- One coordinator owns a directory through an exclusive process lock. All mutations and maintenance are serialized. Conditional versions and operation UUIDs protect concurrent writes and retries. Audit events record actor, action, operation IDs and maintenance counts without passwords, tokens or file contents.
- Temporary signed downloads use HMAC-SHA256, constant-time signature comparison, a random process-local key and a five-minute expiry. Links bind the namespace, name and immutable version. Downloads use attachments and private cache headers. A restart or version pruning invalidates the corresponding link.
- Optional ClamAV `INSTREAM` scanning uses a configured, trusted service endpoint. Only a clean result permits upload publication. Set the scanner's `StreamMaxLength` and file scanning limit to support the 64 MiB object limit, and maintain current virus definitions. Staged bytes remain private, and corrupt replica files move into bounded namespace-specific quarantine.

The prototype has fixed configured accounts and private object storage. Account recovery/MFA, maintained current scanner definitions, encrypted volumes, centralized logging, distributed rate limiting, and independently audited production controls still require further work or infrastructure. The scanner passed protocol fixtures and a local ClamAV test with bundled signatures. The following threat model lists broader release objectives.

## Applicable security control matrix

This local scope uses the control areas of [OWASP ASVS 5.0](https://owasp.org/projects/ASVS). The evidence covers the implemented interfaces and declared local threat model.

| Control area | Verified implementation | Test or observation |
|---|---|---|
| Authentication and anti-automation | Fixed provisioned role accounts, BCrypt, bounded login/Basic windows, configurable address blocks, no interactive registration. | `HttpIntegrationTest`, `RateLimiterTest`; blocking covers IPv4, IPv6, CIDR ranges and spoofed forwarded headers. |
| Session and browser protections | Session rotation and expiry, HttpOnly/SameSite, CSRF, nonce CSP, private response/cache directives, role-specific screens. | `HttpIntegrationTest`, `browser-smoke.cjs`; malicious mutations fail without a valid token. |
| Authorization and API validation | Principal-owned namespaces, operator-only node operations, bounded names, version checks, pagination and structured errors. | `StorageControllerTest`, `StorageCliValidationTest`, `HttpIntegrationTest`, `cluster-smoke.py`. |
| Files and resource limits | Size/quota/session/thread limits, disk spooling, opaque attachments, staged checksum, optional fail-closed scanner, private paths, bounded corrupt-replica quarantine. | `UploadScannerTest`, `UploadSessionsTest`, `ReplicaValidationTest`, `StorageEngineTest`, including harmless EICAR and malformed fixtures. |
| Cryptography and data integrity | Standard SHA-256 and HMAC-SHA256, constant-time signature comparison, random tokens, namespace-scoped content identity and verified reconstruction. | `SignedDownloadsTest`, `AlgorithmsTest`, `PersistentAlgorithmsTest`, `RemoteNodeTest`. |
| Configuration and network boundaries | Privately configured HTTP(S) origins, normalized origin identity, no client-supplied node addresses or redirect following, bounded transport deadline; TLS termination is an external concern for non-local use. | `RemoteNodeTest`, actual Compose fault drill, environment configuration and private replica network. |
| Persistence and recovery | Exclusive process ownership, atomic metadata replacement, conditional/idempotent commits, verified repair before removal, bounded maintenance and offline backup recovery. | `ProcessLockTest`, `MetadataValidationTest`, `StorageEngineTest`, recorded backup and fault drills. |
| Logging and error handling | Structured storage audit events, concise failure responses, environment-supplied credentials, no raw content, keys or passwords in audit. | `HttpIntegrationTest`, `StorageControllerTest`, local Compose logs and the fault drill results. |
| Supply chain | Locked dependencies, runtime SBOM, OS/package advisory snapshots, signed Git commits and verified release pipeline. | [Quality report](QUALITY.md), [release evidence](verification/release-summary.json), and protected-branch CI checks. |

The operational control matrix is scoped to the implemented local product. Deployment-time TLS, external monitoring, encrypted volumes, and public identity enrollment are infrastructure or product extensions with their own acceptance criteria.

## Trust boundaries and engineering controls

- Adopt OWASP ASVS Level 2 as a control baseline for the management API and console. Maintain an asset/trust boundary/abuse-case matrix with security requirements, test identifiers and evidence. Include CLI, network node, worker and integration surfaces according to the architecture.
- Use typed request DTOs, bounded fields, allowlisted filters and output projections. Validate every parser, frame, event, file, numeric dimension and identifier. Prevent SQL injection where a database is used, mass assignment, XSS, unsafe deserialization, command/template injection, prototype pollution in frontend code, SSRF, XXE, path traversal, CRLF, request smuggling and open redirects. Use parameterized queries and safe serializers. Never execute input as code.
- Authenticate with strong password policy and breached-password checks where accounts are enabled. Use verified normalized unique emails and disposable email detection with false-positive review. Argon2id or supported vetted password hashing, MFA for privileged users, one-time hashed reset/verification tokens, rotation, expiry and revocation. Protect authentication and recovery against enumeration and credential stuffing.
- Apply server-side role, account, workspace and object authorization on every sensitive operations API. Use least privilege for workers and nodes. Prevent IDOR/BOLA and horizontal/vertical escalation. Enforce scope in data queries, projections, streams, caches and exports.
- Browser console: secure HttpOnly/SameSite cookies, CSRF tokens and origin validation for cookie-authenticated mutation, fresh nonce-based CSP, restrictive frame/referrer/permissions headers, HSTS under HTTPS, CORS allowlist and XSS-safe output. Prefer secure defaults and documented isolated local configuration.
- Bound concurrent requests, endpoint/account/IP rate limits, queues, thread pools, file sizes, parser depth, CPU work, memory and execution time. Apply overload backpressure, safe 429/503 responses, timeout/deadline propagation and circuit breakers. Protect against DoS and persistent-destructive state scenarios. Test resource saturation and recovery in local sandbox, with no claim of universal DDoS resistance.
- Apply scoped blocklists, temporary cooldowns and administrator-reviewed permanent abuse bans where accounts exist. Preserve reason, actor, expiry, appeal/unban and audit. Enforce at API, CLI token, streaming and background-job boundaries.
- Use fixed-width validated numeric representations or explicit decimal precision and rounding for domain quantities. Avoid overflow, integer truncation and floating-point identity errors. Use atomic compare-and-set, locks or single-writer ownership, versioned updates, transactions and idempotency keys according to invariants. Reject stale or duplicate commands and test races, partial failures, cancellation and retry.
- Keep secrets out of Git, public configuration, browser bundles, logs, images and fixtures. Use environment or secret-store injection, scoped credentials, key rotation, encrypted transport and vetted cryptographic primitives. Verify digital signatures/HMAC for signed events or artifacts, nonce/time/replay protection, checksums for corruption and authorization independently. Never design custom encryption or hashing primitives.
- For uploads and imports, quarantine untrusted content, allowlist extension/content type/magic bytes, cap sizes and decompression ratios, reject malformed/corrupt/truncated files, sanitize names, isolate parsers, scan supported files with updated ClamAV and grant access only after clean verdict. Use harmless EICAR and bounded malformed/archive fixtures. Scanner outage leaves content in quarantine or fails closed. Protect filesystem roots from traversal and symlinks.
- Record append-only security and business audit events with actor, target, scope, timestamp, request/command ID, policy outcome and safe before/after details. Consider hash-chain/signatures for integrity-sensitive journals. Restrict access and avoid secrets, sensitive raw file contents and unnecessary PII. Include retention, export/deletion, incident response and backup/restore drills.
- Java source security: avoid unsafe native serialization, untrusted dynamic class loading, reflection on user-controlled classes, unsafe deserialization and insecure XML parsers. Apply least-privilege process/container accounts, isolated disks/networks, resource limits and no exposed Docker socket in app containers.
- Supply chain: pinned Maven wrapper and toolchain, dependency and plugin scanning, SAST (CodeQL or equivalent), Gitleaks, SBOM generation, Trivy container scanning, minimal workflow permissions, pinned Actions SHAs, reproducible containers, provenance and artifact integrity. No production deploy without authorization.
- AI features are not a project dependency. If an optional model or LLM is later justified by scope, its inputs and outputs are untrusted, tools require typed allowlists/authorization and explicit approval for high-impact changes, and prompt injection, data leakage and misuse tests must precede release.

## Release gate

Maintain a control checklist plus actual test reports. Fix release-blocking security and integrity defects, document remaining findings and verify regression tests. Ensure all tests use synthetic or authorized fixtures and local isolated environments.

The runtime container uses a pinned JRE base and applies available Ubuntu package updates during image construction. The December 23, 2026 OS vulnerability scan confirmed that all six high-severity package findings were resolved after the rebuild. See the [container scan evidence](verification/container-security.json) for remaining medium and low findings.

## Sources

- [OWASP ASVS](https://asvs.owasp.org/)
- [Java 21 secure development and security documentation](https://docs.oracle.com/en/java/javase/21/)
- [OWASP File Upload Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html)

## Domain-specific abuse and failure cases

Object keys are logical IDs, never raw filesystem paths. Validate multipart upload sizes, chunk counts, quotas, MIME/content, ClamAV result and archive limits before release. Use vetted SHA-256 and AEAD via standard libraries, no custom crypto. Scope content dedup to authorized namespace to prevent existence side channels, use signed URLs or scoped credentials, protect node authentication and repair/GC from unauthorized or replayed commands.

- Guard this invariant: Every committed manifest reconstructs identical bytes from verified chunks, unauthorized namespaces cannot read or deduplicate-observe private content.
- Guard this invariant: Object version commits and conditional writes are atomic according to documented policy; no stale/lost acknowledged data within declared fault assumptions.
- Guard this invariant: Reference counts/reachability and garbage collection preserve live versions, corrupt replicas are quarantined and repaired only from verified copies.
