# HTTP API

Base URL for local development is `http://127.0.0.1:8080`. Use HTTPS for a non-local origin. The application uses HTTP Basic for the CLI and form-based session authentication for the browser. Accounts are `operator` and optional `client`, with credentials supplied through environment variables. Every storage operation uses the authenticated account's namespace. API responses are private and non-cacheable.

## Authentication and mutations

`GET /api/csrf` returns `{ "header": "X-CSRF-TOKEN", "token": "..." }`. Retain the response session cookie and submit the token in the indicated header on every POST, PUT and DELETE. Refresh the token after sign-in or session expiry. The CLI performs this exchange automatically.

Use `expected=0` to create a new object, or `expected` equal to the current manifest version for subsequent writes. Supply an operation UUID for uploads, version restores and tombstones. Retrying the same request with the same operation UUID is safe while the original manifest remains retained. Stale versions fail with HTTP 409.

## Routes

| Method | Route | Parameters / body |
|---|---|---|
| GET | `/api/overview` | Namespace metrics, online nodes, verified replicas and membership epoch |
| GET | `/api/objects` | Optional `query`, `includeDeleted`, `page` (0-based), `limit` (1–100) |
| POST | `/api/objects` | Multipart `name`, `expected`, `operation` (UUID), `file` (≤64 MiB) |
| POST | `/api/uploads` | `name`, `expected`, `operation`, `size`, `sha256` |
| GET | `/api/uploads/{id}` | Retrieve staged upload offset |
| PUT | `/api/uploads/{id}` | `offset`, `application/octet-stream` body (1–4 MiB) |
| POST | `/api/uploads/{id}/complete` | Verify staged SHA-256 and conditionally commit manifest |
| DELETE | `/api/uploads/{id}` | Cancel an incomplete staged upload |
| GET | `/api/versions` | `name`, optional `summary=true` to omit chunk arrays |
| GET | `/api/objects/proof` | `name`, `version`, zero-based `chunk` index |
| GET | `/api/download` | `name`, optional `version`, optional single `Range` and `If-Range` headers |
| POST | `/api/download-link` | `name`, `version`; returns a five-minute signed download URL and expiry |
| GET | `/api/download/signed` | `token`; signature-authorized access to one retained version |
| POST | `/api/objects/delete` | `name`, `expected`, `operation` |
| POST | `/api/objects/restore` | `name`, `version`, `expected`, `operation` |
| POST | `/api/objects/prune` | `name`, `expected`, `keep` (1–100) |
| POST | `/api/repair` | Verify and repair target replicas, relocate excess accessible copies |
| POST | `/api/garbage-collection` | Remove unreferenced replicas from accessible nodes |
| GET / POST | `/api/scrub` | Current scrub status / run a bounded batch (`batch`, default 16) |
| GET | `/api/nodes/capacity` | Physical capacity and free bytes; operator only |
| GET | `/api/nodes/cache` | Cache statistics; operator only |
| POST | `/api/nodes/{node}` | `online` (boolean), optional expected `epoch`. Operator only |

Except for multipart files and binary upload parts/downloads, parameters are query or form fields and responses are JSON. The object list returns `items`, `total`, `page` and `limit`. A successful commit returns the immutable manifest with version, operation UUID, timestamp, byte count, SHA-256, Merkle root, chunks and deletion/restore metadata.

### Resumable uploads

Start a session by declaring the file's exact byte count and lowercase SHA-256. The status contains an opaque upload ID, acknowledged offset, size, supported part size and committed state. Send successive parts at the acknowledged offset. A repeated part at an earlier offset succeeds if its bytes match the stored prefix. On transport failure, start again with the same operation UUID or query the session ID to continue from the acknowledged offset. Complete only when offset equals size. Completion verifies the staged file and reuses the engine's conditional idempotent commit.

Sessions are scoped to the account, with up to four active sessions per namespace. Inactive sessions expire after one hour, including through scheduled cleanup. A checksummed sidecar records the acknowledged offset and committed version. Restart recovery truncates unacknowledged partial bytes and preserves completed operation replay while the version remains retained. An optional ClamAV service must return a clean verdict before a staged file can commit.

Signed download URLs authorize the exact namespace, object and retained version for five minutes. The coordinator creates a fresh HMAC key on startup, so a restart invalidates outstanding links. Treat each link as a temporary bearer credential. Pruning the version invalidates access immediately.

## Errors

Common responses include 400 for invalid fields, 401 for expired authentication, 403 for denied authorization or missing CSRF token, 404 for unavailable objects or versions, 409 for conflicting versions or parts, 413 for size or storage limits, 416 for an invalid range, 429 for rate limiting and 503 when verified data or required replica nodes are unavailable. The API returns a concise `message` where an error occurs inside the application. The 429 response includes `Retry-After`.
