# Contracts Repository Instructions

## Development dependency policy

- Development on `main` uses this component’s active snapshot, currently `26.12.1-SNAPSHOT`. Component versions are independent of the product BOM version; follow each dependency’s active snapshot rather than assuming one version across repositories.
- Maven requires a version: do not use `LATEST`, `RELEASE`, or version ranges to stand in for Git `main`. Applications should select the snapshot product BOM; retained component properties are compatibility-test override points, not separate application version choices.
- `.mvn/maven.config` includes `-U` so cached snapshot metadata is refreshed. Every Maven invocation still needs the isolated local repository required below.
- Maven-producing repositories publish Central snapshots on pushes to `main` and manually for recovery. Nightly full-train testing remains separate; snapshot publication is not scheduled nightly. Publication is asynchronous, not an atomic cross-repository transaction; a green merge alone does not mean publication completed. Check the publisher before retrying dependent builds.
- Coordinated changes use compatibility sets before merge. Those runs continue to use exact immutable candidate/baseline versions, not floating snapshots. No composite source reactor or extra Maven profile is introduced.
- Freeze compatible published coordinates for a stable release. Never alter an already published release, connector contract identity, or pipeline release pin to make development float.

This repository owns TPF's framework-neutral authored API, semantic model, DSL, runtime API, portable runtime core,
serialization, runtime protocol, runtime SPI, and representation-provider API. Keep these artifacts usable without
loading a Quarkus or Spring runtime implementation.

## Boundary

- Put a type here only when independently owned components must share its meaning or wire identity.
- Keep runtime hosts, worker implementations, Connector/provider implementations, resolved secrets, tenant policy,
  and deployment wiring outside this repository.
- `pipelineframework-api` owns authored compiler discovery surfaces, including `@PipelineStep` and zero-ORM persistence
  annotations/codecs (`@SnapshotTable`, `@SnapshotId`, `@SnapshotColumn`, `ColumnCodec`); compiler discovery and
  persistence contracts must not depend on Quarkus, Hibernate, or `jakarta.persistence`.
- `pipelineframework-runtime-spi` owns the portable SQL snapshot SPI (`SnapshotSqlAdapter`, `SqlDialect`,
  `SqlDialects`, `SqlTableSpec`, `SqlParameterSink`) with zero ORM or Vert.x client dependencies.
- Preserve serialized/protocol compatibility deliberately. Java source compatibility is insufficient when durable
  values or execution envelopes cross process or release boundaries.
- Do not add source mirrors or fallbacks for another TPF repository. Consumers use released artifacts.

## Cross-repository changes

Compiler semantics belong to `pipelineframework-compiler`; Quarkus/Spring behavior belongs to
`pipelineframework-runtime`; external capabilities belong to `pipelineframework-connectors`. Update the canonical
documentation or ADR in `pipelineframework` when a change moves semantic ownership or alters a public protocol.
Use the GitNexus `tpf` group for cross-repository impact and verify findings in the owning worktree.

## Build and publication

Owner-local verification is the first gate. `.github/tpf-system-tests.json` owns the stable contracts suite command.
`TPF Candidate Build` and the trusted publisher create an immutable, commit-specific contracts candidate;
`tpf/system-tests` records downstream evidence on that exact source SHA.

For an ordinary single-repository pull request, use the candidate publisher and singleton system-test path above.
For a coordinated change, give every participating pull request the same head-branch name under the same GitHub
owner. Candidate intake discovers those open component pull requests and dispatches one deterministic compatibility
set automatically; later intake events for the same set cancel the older in-flight run. Do **not** wait for
participating candidate publishers and do not merge or publish snapshots one repository at a time.

Use the manual
[`TPF System Tests — Compatibility Set`](https://github.com/The-Pipeline-Framework/pipelineframework/actions/workflows/system-test-compatibility-set.yml)
entry point only when a coordinated set intentionally uses different branch names. Supply one stable set ID and
2–10 pull-request URLs, one per line. Both paths pin each exact PR head and current base, build the participating
Maven reactors and derived downstream closure in dependency order into one isolated repository, and report one
`tpf/system-tests` result to every participating SHA. Do not manually add unchanged downstream repositories or
publish intermediate snapshots; the coordinator derives current-main and downstream closure targets. Do not
substitute snapshots, floating branch heads, source checkouts or a composite Maven reactor. See the canonical
[cross-repository system-test runbook](https://github.com/The-Pipeline-Framework/pipelineframework/blob/main/docs/evolve/cross-repository-system-tests.md).

Repository setup requires repository-scoped dispatch credentials. If the workflow exposes them as
`SYSTEM_TEST_APP_ID` and `SYSTEM_TEST_APP_PRIVATE_KEY`, they must belong to a dispatch-only App installed solely on
`pipelineframework`, never the coordinator App. The trusted publisher uses the repository `GITHUB_TOKEN` with
`packages: write`; fork publication additionally requires the
`safe-to-system-test` label. Never expose publication, dispatch or status credentials to owner-suite jobs.

Require a green full train for formal BOM or release promotion.

Always use the repository-local Maven cache:

```sh
./mvnw <goals> -Dmaven.repo.local="$PWD/.m2/repository"
```

Do not introduce Maven profiles except `central-publishing`. It may attach, sign, and deploy artifacts but must not
select another source universe, module graph, or build topology.

Do not commit, push, publish, or change another repository unless explicitly requested.
