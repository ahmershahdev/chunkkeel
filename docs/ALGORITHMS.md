# Algorithms, data structures and correctness plan

**Engineering focus** — Storage internals, distributed algorithms and resilience.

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
