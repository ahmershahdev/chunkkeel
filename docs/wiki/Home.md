<p align="center">
  <img src="https://raw.githubusercontent.com/ahmershahdev/chunkkeel/main/src/main/resources/static/assets/mark.svg" width="88" height="88" alt="Chunkkeel storage mark" />
</p>
<h1 align="center">Chunkkeel</h1>
<p align="center"><strong>Content-addressed object storage and integrity engine</strong></p>

Chunkkeel is a Java 21 content-addressed object storage engine prototype with custom persistent B+ tree metadata, consistent-hash placement, verified replicas, immutable object versions, a responsive web console and command-line client.

[Source repository and local setup](https://github.com/ahmershahdev/chunkkeel#quick-start) · [Releases](https://github.com/ahmershahdev/chunkkeel/releases) · [Verification evidence](https://github.com/ahmershahdev/chunkkeel/blob/main/docs/verification/release-summary.json)

## Portfolio presentation

The portfolio exhibit is prepared for the next portfolio publication. Its canonical links are:

- [Project page](https://ahmershah.dev/projects/chunkkeel)
- [Captioned walkthrough](https://ahmershah.dev/projects/chunkkeel/walkthrough-720.mp4)
- [Two Replicas and a Durability Promise (engineering article)](https://ahmershah.dev/blogs/chunkkeel-two-replicas-and-a-durability-promise)
- [Chunkkeel Case Study (Building Verified Object Storage)](https://ahmershah.dev/blogs/chunkkeel-case-study-verified-object-storage)

## Technology stack

| Layer | Technology |
|---|---|
| Runtime and API | Java 21, Spring Boot 4, Spring MVC, Spring Security |
| Storage and algorithms | Persistent B+ tree, SHA-256, consistent hashing, Merkle trees, LRU/LFU, Bloom filter, Huffman |
| Interface | HTML, CSS, JavaScript and Java HTTP CLI |
| Runtime topology | Docker Compose, one coordinator, three independent replica processes |
| Verification | JUnit, JaCoCo, PIT, JMH, Playwright, axe, Istanbul |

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

The data model represents the stored binary metadata and replica files. See [[Architecture]] for the full UML class diagram, write sequence and recovery guarantees.

## Interface screenshots

| Landing page | Storage overview |
|---|---|
| ![Chunkkeel public landing page](https://raw.githubusercontent.com/ahmershahdev/chunkkeel/main/docs/screenshots/home-desktop.png) | ![Authenticated storage overview](https://raw.githubusercontent.com/ahmershahdev/chunkkeel/main/docs/screenshots/console-desktop.png) |
| **Replica topology** | **Dark appearance** |
| ![Replica health and repair dashboard](https://raw.githubusercontent.com/ahmershahdev/chunkkeel/main/docs/screenshots/replicas-desktop.png) | ![Dark storage console](https://raw.githubusercontent.com/ahmershahdev/chunkkeel/main/docs/screenshots/console-dark.png) |

[Mobile console](https://raw.githubusercontent.com/ahmershahdev/chunkkeel/main/docs/screenshots/console-mobile.png) · [Tablet layout](https://raw.githubusercontent.com/ahmershahdev/chunkkeel/main/docs/screenshots/console-tablet.png)

## Verification

| Gate | Result |
|---|---:|
| Java branches | 100% (1,380/1,380) |
| Browser JavaScript branches | 100% (258/258) |
| JUnit | 69 passed |
| Core mutation detection | 409/413 |
| JMH | 28 configurations |
| Backup recovery | 30/30 versions verified |

## Engineering guides

- [[Roadmap]] — milestone scope and delivery evidence.
- [[Architecture]] — system boundaries, logical ERD, UML and request sequence.
- [[Algorithms]] — data structures, complexity, and correctness invariants.
- [[API]] — HTTP and CLI usage, upload and download contracts.
- [[Design]] — responsive interfaces and interaction patterns.
- [[Security]] — authorization, abuse protection and integrity.
- [[Quality]] — coverage, multi-client workloads, benchmarks and recovery.
- [[Milestone-Acceptance]] — acceptance evidence for all ten milestones and the additional fault and workload experiments.

[LLM reference index](https://github.com/ahmershahdev/chunkkeel/blob/main/llms.txt) · [Complete reference](https://github.com/ahmershahdev/chunkkeel/blob/main/llms-full.txt) · [Milestones](https://github.com/ahmershahdev/chunkkeel/milestones)
