# Algorithms, data structures and correctness plan

**Engineering focus** — Storage internals, distributed algorithms and resilience.

## Implemented contracts

| Component | Implementation and complexity |
|---|---|
| `Content`, `Chunker`, `MerkleTree` | Fixed or rolling content-defined streaming chunk reads, SHA-256 with namespace separation, O(n) file hashing. Rolling boundaries span 64–256 KiB. Merkle construction is O(c) hashes for c chunk references, and update/proof uses O(log c) hashes. Odd levels duplicate their final leaf. |
| `BPlusTree` | Fanout-32 index with binary-searched keys, recursive leaf/internal splits, borrowing/merging on removal, and a linked leaf chain. Point lookups and mutations are O(log n) for fixed fanout, and a range scan is O(log n + k). Persisted page topology is validated during restore. Tombstones preserve object identity. |
| `HashRing` | SHA-256 virtual positions, a sorted ring and clockwise traversal until two distinct nodes are located. Construction is O(v log v) for v virtual positions, placement starts at O(log v) plus the number of positions traversed. |
| `LruCache`, `LfuCache` | 128-entry hash maps with recency links or frequency buckets and recency tie-breaking. Expected O(1) access, update, eviction and invalidation. The engine serializes access and invalidates a key after its durable commit. |
| `BloomFilter` | Add-only bitset with double hashing and a fixed number of probes. Positive results are checked against the full index. Startup reconstructs the hint from persisted keys. |
| `MetadataStore` | Checksummed, atomically replaced fixed-page index and manifest payload snapshot. Each mutation takes O(m) time and memory for m retained metadata bytes. The loader validates topology, references and checksums. |
| `HuffmanCodec` | Bounded chunk-level compression experiment; frequency collection O(n), alphabet tree O(a log a), bit-level encoding proportional to encoded bit length, where a ≤ 256. Raw storage format remains unchanged. |
| `StorageEngine` | Serializes conditional mutations and verifies both target replicas before manifest publication. Repair reads and verifies retained chunks, then copies to the current placement and removes verified excess copies. Pruning changes reachability atomically, and collection removes only unreferenced replicas. |

The tests use fixed random seeds, ordered-map reference comparisons, page reload and migration, LFU eviction ordering, Bloom false-positive sampling, rolling boundary resynchronization, incremental Merkle proof verification, compression round trips, concurrent conditional writes, persistence/corruption fixtures and network replica outage recovery.

The [milestone experiment](benchmarks/milestone-experiment.json) records 10,000 deterministic placements across three nodes (2,779, 3,469, and 3,752 primary assignments). Adding a fourth node moved 2,642 primary assignments exclusively to the new node, and removing the third node moved its 3,752 assignments without moving unrelated keys. The engine-sized Bloom filter produced 23 false positives from 20,000 absent probes (0.115%) and no false negatives across 2,000 inserted keys. On 256 KiB of repeated data the experimental Huffman encoding used 15 bytes and Deflate used 278 bytes; seeded random data used 263,434 and 262,230 bytes respectively. These measurements supplement the existing reference-oracle tests and JMH suite.

The core of the project is Java DSA and OOP. Each structure needs a documented contract, tested invariants and a baseline comparison alongside its meaningful product workflow. Do not substitute an external engine for the core algorithms.

| Data structure / algorithm | Complexity target or analysis | Applied purpose |
|---|---|---|
| Content-addressed chunks and hash index | Expected O(1) hash lookup; streaming O(file bytes) | Chunk boundaries, deduplication and verified reconstruction. |
| Persistent B+ tree | O(log_B n) page lookup/update with documented fanout | Namespace/object metadata and ordered listing. |
| Consistent hash ring with virtual nodes | O(log n) lookup plus replication selection | Placement, membership changes and measured redistribution. |
| Merkle tree | Build O(n), proof/reconciliation update O(log n) for balanced tree | Integrity and anti-entropy comparisons. |
| LRU/LFU caches and Bloom filters | O(1) expected lookup/evict where implementation supports it | Hot metadata/chunk lookup and negative lookup optimization. |
| Compression and quorum protocol | Measure CPU/space tradeoffs and latency; demonstrate consistency model | Huffman or bounded compression experiment, versioned manifests, replication and repair. |

## Required engineering evidence

- Specify input constraints, preconditions/postconditions, edge cases, equality/comparator contracts, worst/average-case time and space, deterministic tie-breaking, thread-safety and resource limits for each implementation.
- Build reference/oracle implementations using standard Java collections, exhaustive small inputs or mathematically known results. Use randomized/differential tests and fixed seeds to detect divergence.
- Verify these project invariants:
  - Every committed manifest reconstructs identical bytes from verified chunks, unauthorized namespaces cannot read or deduplicate-observe private content.
  - Object version commits and conditional writes are atomic according to documented policy; no stale/lost acknowledged data within declared fault assumptions.
  - Reference counts/reachability and garbage collection preserve live versions, corrupt replicas are quarantined and repaired only from verified copies.
- Document where theoretical complexity differs from measured allocation/cache/GC behavior. Use JMH forks/warmups and comparable datasets. Preserve reproducible benchmark commands and raw result artifacts, and show actual benchmark plots at M10.
- Prefer standard crypto and security libraries for cryptographic operations. Educational DSA work applies to the business engine and data structures, not reinventing security primitives.

See [Quality plan](QUALITY.md) for coverage, mutation, concurrency and multi-client release verification.

## Domain references

- [Dynamo: Amazon's highly available key-value store](https://cdn.amazon.science/ac/1d/eb50c4064c538c8ac440ce6a1d91/dynamo-amazons-highly-available-key-value-store.pdf) — consistent hashing, replica placement and Merkle-based reconciliation. Specify the project's own consistency, durability and failure assumptions.
- [CMU Database Systems — Tree Indexes](https://15445.courses.cs.cmu.edu/fall2023/notes/08-trees.pdf) — B+ tree invariants, page layouts and range navigation. Use reference examples as test cases.
