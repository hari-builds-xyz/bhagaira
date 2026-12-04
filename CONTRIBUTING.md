# Repository rules

These rules keep the repository public-safe and its history trustworthy. They apply to every change, including mine.

## 1. Nothing personal, ever

The repo is public. Never commit, in files, code comments, test fixtures, commit messages or PR text:

- health, injury or medical details, or body measurements
- biometric values from real runs (heart rate, RR intervals, gait metrics), raw session logs or GPS tracks
- personal goals, race plans, training history, purchases or prices
- real names other than credited authors, email addresses other than GitHub noreply, phone numbers
- machine user names or absolute user paths (write `%USERPROFILE%` or `$HOME`)
- device identifiers: adb serials, IMEIs, Bluetooth MAC addresses, strap unit IDs
- home location, locale or anything that pins down where someone lives
- secrets, tokens or keys

Personal notes and data belong in `private/` and session logs in `logs/`; both are git-ignored. Test fixtures built
from real captures have identifiers zeroed and keep only the bytes the test needs.

## 2. Voice

README, docs, `docs/LOG.md` and commit messages are written in the author's first person ("I added…") or in neutral
technical prose. AI assistance is credited only through a `Co-Authored-By:` trailer, never as the narrator.

## 3. Branches and pull requests

- `main` is protected: no direct pushes, no force-pushes, no deletion.
- Every change goes through a branch and a pull request, merged with squash once CI is green.
- The `privacy-scan` and `unit-tests` checks must pass before merging.
- History is never rewritten after launch. A mistake is fixed forward in a new PR (and a leaked secret is rotated).

## 4. Project log

Every PR that changes code, tooling or design adds a dated entry to `docs/LOG.md`: summary, dependencies added or
changed, and what changed in the repo, so any point can be traced back. Results are described technically
("artifacts withheld at 20 %"), never as personal biometric numbers.

## 5. Commits

Imperative subject under 72 characters, a body that says why. Author email is the GitHub noreply address.

## Privacy scan

`tools/privacy-scan.sh` runs in CI on every PR. It fails on generic leaks (user paths, emails, MAC addresses, serial
or IMEI patterns, keys) and on any term in a private deny-list: the `PRIVACY_DENYLIST` repository secret in CI and
`private/denylist.txt` locally (one case-insensitive term per line). Run it before pushing:

```sh
bash tools/privacy-scan.sh
```
