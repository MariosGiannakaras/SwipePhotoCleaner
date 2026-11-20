# Working in SwipePhotoCleaner

Read PLAN.md for product decisions and acceptance criteria and STATUS.md for the current phase. Inspect relevant repository instructions, changes and active branches or PRs before editing. Keep approved decisions distinct from proposals. Reuse the same documents and preserve other contributors' changes.

- Keep app-authored UI, messages and mockup copy in English. Preserve real folder names verbatim.
- A swipe can record a local decision. Physical moves and trash operations require explicit review and confirmation. Never substitute copy-and-delete for a move or permanent deletion for trash.
- Follow the user's six-screen design and keep interactions simple. Avoid adding screens or settings for implementation details.
- Work in coherent, verifiable checkpoints. Update STATUS.md with what changed, checks actually performed, remaining work and handoff in the same commit as implementation checkpoints. Push when the workflow permits. Record design-only work as such.
- No automatic CI on pushes, pull requests or schedules. The only allowed GitHub workflows are manually dispatched Screenshots and Build APK, when needed. Run other development checks in a capable development environment. Use synthetic media for screenshots and tests.
- Agents own validation. Distinguish code inspection, emulator execution, visual inspection and actual Samsung One UI evidence. Deliver an installable APK when the app is complete. The user does not perform intermediate device QA.
