# Working in SwipePhotoCleaner

Read PLAN.md for product decisions and acceptance criteria and STATUS.md for the current phase. Inspect relevant repository instructions, changes and active branches or PRs before editing. Keep approved decisions distinct from proposals. Reuse the same documents and preserve other contributors' changes.

- Keep app-authored UI, messages and mockup copy in English. Preserve real folder names verbatim.
- A swipe can record a local decision. Physical moves and trash operations require explicit review and confirmation. Never substitute copy-and-delete for a move or permanent deletion for trash.
- Follow the user's six-screen design and keep interactions simple. Avoid adding screens or settings for implementation details.
- Work in coherent, verifiable checkpoints. Update STATUS.md with what changed, checks actually performed, remaining work and handoff in the same commit as implementation checkpoints. Push when the workflow permits. Record design-only work as such.
- No automatic CI on pushes, pull requests or schedules. The only allowed GitHub workflows are manually dispatched Screenshots and Build APK, when needed. Run other development checks in a capable development environment. Use synthetic media for screenshots and tests.
- Agents own validation. Distinguish code inspection, emulator execution, visual inspection and actual Samsung One UI evidence. Deliver an installable APK when the app is complete. The user does not perform intermediate device QA.

## Resuming from a new chat

A request to continue this repository resumes the first unfinished checkpoint in STATUS.md. Open this file and STATUS.md, then the relevant portion of PLAN.md. Inspect the active remote branch, recent commits, open PRs and relevant local changes. If a work branch or draft PR is newer than the handoff on main, read its STATUS.md and diff before choosing where to resume. Reconcile a stale handoff with Git and continue with the next concrete action.

Keep approved behavior and the reason for significant decisions in PLAN.md. Maintain a current handoff and a short chronological checkpoint log in STATUS.md. For each meaningful checkpoint record the outcome, affected paths, branch or PR, and the first remaining action. Record actual commands/checks and their results, failures, fixes, unverified behavior and blockers. Link the reviewed revision and screenshot or APK evidence when those exist. A checkpoint's own commit can be found in the Git history of its STATUS.md entry.

Push progress in small coherent increments throughout a session. If work must stop mid-change, preserve viable partial work on a work branch, mark it in progress and record what is incomplete and how to validate it. Report any unsuccessful push explicitly. Keep personal photos, signing keys, credentials and private device paths out of tracking.
