# F-Droid port work

This directory tracks the full-featured F-Droid port. See [FDROID_PORT_PLAN.md](../docs/FDROID_PORT_PLAN.md) for architecture, blockers, phases, and feature-parity acceptance criteria.

The F-Droid flavor is not yet ready to build or submit. In particular, the existing native PHP/MariaDB staging script downloads Termux binary packages, and the app currently compiles Play Billing in the common source set. GeckoView artifact acceptance and yt-dlp runtime behavior also need review.

Do not submit this branch to F-Droid until the blocking items and regression checklist are resolved.
