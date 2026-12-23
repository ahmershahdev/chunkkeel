# Contributing

1. Read the README, roadmap, algorithms, architecture, security and quality documents.
2. Choose an open milestone issue and create a focused branch from main.
3. Implement first-party Java algorithms and document contracts, invariants and complexity. Keep the core independent of application frameworks.
4. Add deterministic JUnit/reference/property tests for changes, corruption/failure cases and concurrent behavior where applicable. Run `mvnw.cmd verify` on Windows or `bash ./mvnw verify` on Linux/macOS. Run the relevant JMH, Docker and browser workflows documented in the README. The `release-verification` profile enforces the release branch coverage gate.
5. Submit a pull request linking the issue with scope, tests and actual results, security/data-integrity review, benchmark evidence for performance claims, screenshots for UI changes and recovery/rollback notes.
6. Address review findings, add regression tests and update documentation before merge.

Use only authorized or synthetic data. No secrets, credential material, private records or unlicensed assets. Report vulnerabilities privately using SECURITY.md.
