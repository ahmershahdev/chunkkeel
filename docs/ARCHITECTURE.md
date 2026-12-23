# Architecture

The implementation is a Java 21 modular monolith with optional independent replica processes. The engine package is framework-independent. Spring Boot adapters handle HTTP, authentication and server-rendered pages, while the browser and CLI use the same HTTP API.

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

In local mode, `ReplicaNode.Local` stores each node under a separate directory. In network mode, `RemoteReplicaNode` calls `NodeServer` over configured HTTP(S) origins on a private network. The coordinator never accepts a user-supplied node address. Node requests use a configured bearer token. Production networks require secure transport and credential management.

```mermaid
classDiagram
    class StorageController
    class UploadSessions
    class UploadScanner
    class SignedDownloads
    class IntegrityMaintenance
    class StorageEngine
    class MetadataStore
    class MembershipStore
    class BPlusTree
    class MetadataCache
    class LruCache
    class LfuCache
    class BloomFilter
    class Chunker
    class HashRing
    class ReplicaNode
    class RemoteReplicaNode
    class LocalReplicaNode["ReplicaNode.Local"]
    class NodeServer
    StorageController --> StorageEngine
    StorageController --> UploadSessions
    StorageController --> UploadScanner
    StorageController --> SignedDownloads
    UploadSessions --> UploadScanner
    UploadSessions --> StorageEngine
    IntegrityMaintenance --> StorageEngine
    StorageEngine *-- MetadataStore
    StorageEngine *-- MembershipStore
    StorageEngine *-- BPlusTree
    StorageEngine *-- MetadataCache
    StorageEngine *-- BloomFilter
    StorageEngine *-- Chunker
    StorageEngine ..> HashRing
    StorageEngine o-- ReplicaNode
    MetadataCache <|.. LruCache
    MetadataCache <|.. LfuCache
    ReplicaNode <|.. RemoteReplicaNode
    ReplicaNode <|.. LocalReplicaNode
    RemoteReplicaNode ..> NodeServer : HTTP
    NodeServer --> LocalReplicaNode : ReplicaNode.Local
```

## Data model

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

This is a logical model for the snapshot and replica files. A namespace is the authenticated account name. An object key is the validated namespace and object name. The metadata snapshot maps each key to a monotonically versioned immutable history. Chunk IDs are SHA-256 of namespace bytes, a zero byte and the raw content. Each replica stores the exact raw chunk under `node/namespace/id`, so content identity is namespace-isolated. Startup restores the B+ tree's persisted page topology and linked leaves. The leaf chain provides ordered range scans.

```mermaid
sequenceDiagram
    participant Client
    participant Coordinator
    participant NodeA as Replica A
    participant NodeB as Replica B
    participant Metadata
    Client->>Coordinator: Upload with expected version and operation UUID
    Coordinator->>Coordinator: Validate scope and current version
    loop Each chunk
        Coordinator->>NodeA: Verify or atomically write chunk
        Coordinator->>NodeB: Verify or atomically write chunk
    end
    Coordinator->>Metadata: Flush and atomically replace manifest snapshot
    Coordinator->>Coordinator: Update B+ tree and invalidate cache
    Coordinator-->>Client: Committed immutable manifest
```

## Consistency and recovery

- A single coordinator process exclusively locks its data directory and serializes engine operations. Conditional version checks and mutation persistence occur under the same monitor. Requests with a repeated operation UUID and matching content/version return the retained original manifest. After retention pruning, a stale expected version still prevents replay from creating another version.
- Replica writes must succeed on two distinct available nodes before publishing an upload or restore. A failed upload leaves no visible manifest. Best-effort cleanup removes newly written unreferenced copies, and garbage collection can recover orphaned copies after a process failure.
- Each independently configured replica process and storage directory is a logical node failure domain. Remote HTTP(S) origins are normalized for host case, trailing slashes and effective default ports before uniqueness is checked. The coordinator rejects duplicate origins instead of counting endpoint aliases toward a write quorum. A single-host Compose cluster demonstrates node-process failure isolation, while physical host/rack isolation requires independently placed infrastructure.
- Every stored chunk is independently verified before contributing to a reconstruction. The entire reconstructed object is checked against the manifest SHA-256 before returning bytes. A corrupted or inaccessible copy is skipped when another verified replica exists.
- Node repair uses verified copies, writes missing target replicas and checks both targets before deleting an extra accessible non-target copy. Unavailable nodes are excluded from placement. Rejoining nodes can be repaired and relocated. Membership configuration persists with a checksummed epoch, and conditional operator updates reject stale epochs. Scheduled scrub batches check integrity incrementally, while damaged copies move into a bounded private quarantine.
- A tombstone hides an object from active listings without removing its history. Pruning keeps at least the current version, invalidates the metadata cache, and permits orphan collection. History expiration is explicit.
- Browser uploads use a bounded staged upload service. The client declares the total size and SHA-256, sends 4 MiB parts at explicit offsets, and retries identical parts safely. Only complete, checksum-matching data enters the conditional engine commit. The staged file and checksummed sidecar retain acknowledged parts across coordinator restarts. Sessions expire after one hour of inactivity. A configured scanner must return a clean verdict before a commit.

## Persistence and limits

The `CK02` binary format stores fixed 8 KiB B+ tree pages, separators, child and leaf links, and pointers into a separate manifest payload region within the same checksummed snapshot. The reader accepts the earlier `CK01` format and migrates on the next metadata commit. Commit writes a temporary file, forces its file channel, atomically replaces the snapshot, and attempts to force its parent directory where supported. Startup checks the digest, page topology and manifest references. The process owns the entire data directory. Atomic rename requires a compatible filesystem. Abrupt power-loss durability depends on filesystem and operating-system behavior. The complete snapshot is still rewritten on every mutation.

Replica nodes apply the same atomic-write procedure under private namespace directories. Coordinator snapshots are limited to 64 MiB, 2,000 object keys, 100 retained versions per key, 64 MiB per object and 1 GiB of logical retained data per namespace. Downloads reconstruct a bounded object in memory to verify it before serving full or single-range contents. Four concurrent download slots limit large response allocations, with a short wait and 503 backpressure when saturated.

## Boundaries and future work

This prototype uses a single serializing coordinator, scheduled bounded verification and manually initiated full repair and garbage collection. Multi-coordinator consensus, online incremental page writes and storage-level encryption remain future work. Multi-process node mode uses a private authenticated internal protocol. Back up coordinator metadata and replica volumes together with all processes stopped and verify a restore before relying on a backup.

### Offline backup and recovery

1. Stop accepting uploads and stop the coordinator and all replica processes. For Compose, `docker compose stop` preserves the four named volumes.
2. Copy the complete local data directory, or archive each of the four named Compose volumes read-only. Retain the mappings between node IDs and volumes, and keep the copies private. Include metadata, membership, staged upload files, replica files and quarantine directories in the same recovery point.
3. Verify the backup by restoring into fresh isolated directories or a separate local Compose project with fresh credentials. Start the replica nodes first, then the coordinator. Inspect namespace overview, retrieve every retained version, verify SHA-256, and run scrub/repair on the restored copy.
4. Preserve the original backup until the independent restore passes. In case of checksum or topology failure, stop the restored instance and investigate the backup rather than overwriting the original.

See the [roadmap](ROADMAP.md) and [milestone acceptance matrix](MILESTONE-ACCEPTANCE.md) for the delivered scope and verification.

### Incident and recovery runbook

| Symptom | Response and verification |
|---|---|
| API returns 429 | Honor `Retry-After`, stop repeated writes, and resume the same operation ID or staged upload offset. Verify the version history before retrying a conditional mutation. |
| A configured address is blocked | Review the operator-controlled `CHUNKKEEL_BLOCKED_ADDRESSES` rule, adjust it only for an authorized connection, restart the local coordinator, then check login and namespace scope. |
| Replica is unavailable or a proof fails | Inspect overview and node capacities, retain the existing versions, and restore connectivity. With two available nodes, initiate repair and recheck replica health and the downloaded SHA-256. Never remove the last verified copy. |
| Node process killed or partitioned | Confirm the affected node and current membership epoch. Verify reads from the available copy, run repair after enough nodes are reachable, rejoin the protected node, then reconcile placement. The dedicated test harness in `scripts/fault-drill.py` reproduces both incidents. |
| Metadata cannot be loaded or no verified copies remain | Stop mutations and preserve the data volume. Restore an independently verified offline backup into separate directories or a separate Compose project, verify the entire retained version inventory, and only then resume authorized operations. |
