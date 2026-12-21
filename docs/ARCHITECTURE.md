# Proposed Java architecture

The algorithm layer is ordinary Java with explicit contracts and no framework dependencies. Spring Boot exposes domain services through an API, and an original lightweight browser console and CLI make the engine useful and observable. Maven modules separate domain/algorithms, application, persistence/network adapters, APIs, UI and benchmark code. This is planning documentation to validate in M1.

```mermaid
flowchart TD
    C[CLI client or browser console] --> A[Spring Boot API adapter]
    A --> S[Application services and authorization]
    S --> D[Domain objects and invariants]
    D --> E[Custom Java algorithm engine]
    S --> P[Repository and persistence ports]
    P --> I[File or database adapters]
    E --> W[Bounded workers and event processing]
    W --> J[Durable journal or snapshots as needed]
    S --> O[Audit and operational metrics]
    W --> O
    T[Reference oracles and JMH] --> E
```

## Module boundaries

- `chunking` — planned Java module or package; refine ownership, public interfaces and dependencies in M1.
- `metadata` — planned Java module or package; refine ownership, public interfaces and dependencies in M1.
- `index` — planned Java module or package; refine ownership, public interfaces and dependencies in M1.
- `node` — planned Java module or package; refine ownership, public interfaces and dependencies in M1.
- `coordinator` — planned Java module or package; refine ownership, public interfaces and dependencies in M1.
- `replication` — planned Java module or package; refine ownership, public interfaces and dependencies in M1.
- `integrity` — planned Java module or package; refine ownership, public interfaces and dependencies in M1.
- `api` — planned Java module or package; refine ownership, public interfaces and dependencies in M1.
- `console` — planned Java module or package; refine ownership, public interfaces and dependencies in M1.
- `benchmarks` — planned Java module or package; refine ownership, public interfaces and dependencies in M1.

## Object-oriented design

- Model immutable value objects and domain entities with clear invariants at construction and mutation boundaries. Use encapsulation, abstraction and polymorphism where behavior differs. Favor composition, interface segregation and dependency inversion. Avoid anemic data bags, god classes, unnecessary inheritance and speculative design patterns.
- Use strategy interfaces for interchangeable algorithms, ports/adapters for persistence/network, event or command objects for state changes where useful. Use factories only when construction genuinely needs policy or multiple implementations.
- Explicitly document collection contracts, comparator tie-breaking, equality/hash semantics, ownership, state transitions, thread safety, time/space complexity and failure behavior. Use generics when types support reuse or compile-time safety.
- Implement named core structures and algorithms in first-party Java. Java collections and libraries can serve as reference oracles and infrastructure. Use battle-tested standard libraries for cryptography, HTTP/TLS, serialization and filesystem operations.
- Prefer immutable snapshots, explicit ownership and bounded executors or virtual threads for appropriate I/O. Every shared mutable structure needs a documented concurrency model with tests.

## Logical data model (initial ERD)

```mermaid
erDiagram
    NAMESPACE ||--o{ OBJECT : stores
    OBJECT ||--o{ OBJECT_VERSION : versions
    OBJECT_VERSION ||--|{ MANIFEST_ENTRY : lists
    CHUNK ||--o{ MANIFEST_ENTRY : referenced_by
    CHUNK ||--o{ REPLICA : stored_as
    STORAGE_NODE ||--o{ REPLICA : holds
    MEMBERSHIP_EPOCH ||--o{ STORAGE_NODE : observes
    OBJECT_VERSION ||--o{ INTEGRITY_EVENT : audited
```

## Initial UML class diagram

Refine these responsibilities, public contracts and ownership boundaries in M1 before implementing the core modules.

```mermaid
classDiagram
    class Chunker {
        <<interface>>
        +chunk(InputStream input)
    }
    class FixedSizeChunker
    class Manifest
    class ChunkIndex {
        +lookup(ContentId id)
    }
    class BPlusTree
    class HashRing {
        +place(ContentId id)
    }
    class StorageNode {
        +put(Chunk chunk)
        +get(ContentId id)
    }
    class ReplicaCoordinator {
        +commit(Manifest manifest)
    }
    class MerkleTree
    class RepairService
    Chunker <|.. FixedSizeChunker
    Manifest --> ChunkIndex
    ChunkIndex *-- BPlusTree
    ReplicaCoordinator --> HashRing
    ReplicaCoordinator --> StorageNode
    ReplicaCoordinator --> Manifest
    RepairService --> MerkleTree
    RepairService --> ReplicaCoordinator
```

## Proposed technology stack

| Layer | Approach |
|---|---|
| Java | Java 21 LTS, Maven Wrapper, compiler toolchain, structured domain packages |
| Core algorithms | Java generics and implementations in project source |
| API | Spring Boot, validation, Spring Security, OpenAPI |
| Interface | Java CLI and lightweight accessible browser console |
| Persistence | Purpose-built persistent data formats and compatible database/file adapters as justified |
| Test | JUnit, Mockito, JaCoCo, PIT, jcstress, Testcontainers, Playwright |
| Benchmarks | JMH and end-to-end seeded scenario/load harness |
| Operations | Docker Compose, GitHub Actions, structured metrics/logs/traces |

## Local delivery

M1 establishes pinned Maven wrapper and Java 21 toolchain or container profile. Java 17 is currently installed on the workstation, so Java 21 must be provisioned through the project/toolchain or Docker when implementation begins. This avoids changing the machine-wide Java setup during repository planning. Use checked-in non-secret config examples and deterministic seeded fixtures.
