# Chunkkeel engineering wiki

A Java-first multi-node object storage prototype with custom content chunking, deduplication, persistent indexes, replica placement, versioned manifests, integrity validation, recovery and fault injection.

**Status:** Locally verified Java 21 storage engine, independent replica nodes, object lifecycle API, browser console and CLI. The M9 Java and browser-script branch gates both passed at 100%. M10 evidence, benchmarks and release documentation are prepared for local use. The roadmap records the remaining publication steps.

- [[Roadmap]] — M1–M10.
- [[Architecture]] — Java modules, stack, logical ERD and OOP.
- [[Algorithms]] — custom structures, complexity targets and invariants.
- [[Design]] — useful product interfaces and visualizations.
- [[Security]] — authorization, abuse cases and data integrity.
- [[Quality]] — 100% branch gate, benchmarks, concurrency, Docker and E2E.

[Repository](https://github.com/ahmershahdev/chunkkeel) · [Milestones](https://github.com/ahmershahdev/chunkkeel/milestones) · [Issues](https://github.com/ahmershahdev/chunkkeel/issues)

See the main repository README for local setup, Docker Compose configuration, verification and benchmark commands.
