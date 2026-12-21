# Security engineering and threat model

Status: planned controls and evidence requirements. Start security in M2 and verify throughout development.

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

## Sources

- [OWASP ASVS](https://asvs.owasp.org/)
- [Java 21 secure development and security documentation](https://docs.oracle.com/en/java/javase/21/)
- [OWASP File Upload Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html)

## Domain-specific abuse and failure cases

Object keys are logical IDs, never raw filesystem paths. Validate multipart upload sizes, chunk counts, quotas, MIME/content, ClamAV result and archive limits before release. Use vetted SHA-256 and AEAD via standard libraries, no custom crypto. Scope content dedup to authorized namespace to prevent existence side channels, use signed URLs or scoped credentials, protect node authentication and repair/GC from unauthorized or replayed commands.

- Guard this invariant: Every committed manifest reconstructs identical bytes from verified chunks, unauthorized namespaces cannot read or deduplicate-observe private content.
- Guard this invariant: Object version commits and conditional writes are atomic according to documented policy; no stale/lost acknowledged data within declared fault assumptions.
- Guard this invariant: Reference counts/reachability and garbage collection preserve live versions, corrupt replicas are quarantined and repaired only from verified copies.
