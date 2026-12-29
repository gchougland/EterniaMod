# Working together

- Use separate Git worktrees for concurrent Claude and Codex work. Commit each task when it is finished and verified, and leave another agent’s in-progress changes to that agent.

# Database access on Hytale servers

- Never run JDBC, a store transaction, or a service that might query storage on a world thread or the server tick thread. This includes UI builds, HUD refreshes, ECS systems, commands and interaction callbacks. A cache miss is a database call. Never wait on a database future from these threads.
- Capture immutable identifiers on the owning world thread. Run storage work on a dedicated, bounded worker. Batch related reads with `EterniaServices.batch` and fetch known keys together. Keep the transaction short. Keep world access, file I/O, network calls and waits outside it. Never hold a simulation lock while acquiring a connection or waiting on storage.
- Recurring UI and simulation work reads an in-memory snapshot. Coalesce refreshes per world, player or page, including in-flight work. Bound queue growth and discard obsolete work on disconnect, world unload and shutdown. The current PostgreSQL adapter serializes transactions under one advisory lock. More workers or connections alone cannot fix contention.
- Treat display snapshots as advisory. For a mutation, authorize and commit against current records on the worker. Dispatch the game result to the owning world and revalidate the player, world and object before touching ECS or UI. Keep retries idempotent and preserve authoritative writes across shutdown.
- Verify changes to these paths with deliberately delayed storage and multiple actors. Assert the world stays responsive, queue depth stays bounded, shutdown drains, and committed state survives restart. The December 1 alpha freeze occurred when a recurring station HUD queried PostgreSQL on the housing world thread.

# Player facing text

- Use simple, nontechnical wording. Players do not need implementation details.
- Do not use dashes in player facing sentences. Markdown list markers are fine.

# Changelog

- Record completed changes in the latest version marked `Unreleased` in `CHANGELOG.md`.
- If no version is marked `Unreleased`, add a new version section above the latest release, using the next patch version unless a different version is requested.
- Keep entries non-technical, player-facing, short, and to the point.
- Put each entry under a `###` heading for its subject, such as Teleporters or Quests and Journal. Add a heading if none fits.
- Do not add changelog entries for fixes or changes to features first added in the current unreleased version.
- Include only changes actually made; do not claim unverified performance gains.
