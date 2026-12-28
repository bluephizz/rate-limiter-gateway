# Agent instructions

The specification for this repository is the `*-roadmap.md` file in the root. It outranks your memory, earlier summaries and existing code. If code and roadmap disagree, the code is wrong until the user approves a change.

Approved decision records in `docs/adr/` amend the roadmap and take precedence where they differ. Read them whenever you read the roadmap.

Do not edit the roadmap or this file.

## Every session and after any context reset
1. Read `PROGRESS.md` (if it exists), then the whole roadmap. Read it with your file tool; do not inline it here.
2. Run `git status` and `git log --oneline -15`.
3. State the current phase and next task.

## Before each phase
1. Re-read the roadmap's contract sections (3 to 6) and that phase. Do not work from memory.
2. In `PROGRESS.md`, list each "Done when" item and contract the phase touches, with the test that will prove it.

## While working
- One phase at a time. Build only what the roadmap asks: no extra features, libraries, modules or refactors. Put ideas under "Later" in `PROGRESS.md`.
- Java 21, Spring Boot 3.5.x. Do not upgrade major versions or use Boot 4 APIs.
- Use the exact names in the contracts (paths, status codes, keys, columns, events, properties).
- Test first for concurrency and limit logic. Concurrency tests use real containers, not mocks, and start requests together.
- Never weaken, skip, disable or delete a test to pass. Do not add retries or longer sleeps to hide a race. A wrong test may be fixed only with the reason written in `PROGRESS.md`.
- No stubs, hard-coded results or test-only branches in production code.
- Never invent benchmark numbers or claim a command passed without running it.
- Update `PROGRESS.md` and commit after each passing task.

## Phase gate
A phase is done only when all of these pass, in order:
1. `./mvnw clean verify` for the whole project, so earlier phases are rechecked.
2. Every "Done when" item of this phase, actually run. Record command and result.
3. Concurrency tests, if present, pass 5 runs in a row.
4. Review `git diff <previous phase tag>` against the contracts (for Phase 0, review the whole tree). Look for: contract mismatches, weakened or removed tests, `@Disabled`, TODOs, stubs, swallowed exceptions, unrequested additions. Fix, then repeat from step 1.
5. Commit and tag `phase-N`.

Then stop and wait for approval, unless the user's prompt explicitly says to continue automatically. Never continue past a failed gate.

## Ask before
- Changing a contract in roadmap sections 3 to 6, departing from the roadmap, or adding infrastructure. Record approved departures in `docs/adr/`.
- Deleting files you did not create, or running `docker system prune` or `down -v` on anything outside this project.
- Moving or deleting a phase tag, rewriting git history, pushing to a remote or spending money.
- Continuing after a test still fails following three distinct fix attempts.
