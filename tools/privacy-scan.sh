#!/usr/bin/env bash
# Fails if tracked files (or extra text given on stdin with --stdin) contain personal or identifying data.
# Generic patterns live here; personal terms come from a private deny-list that is never committed:
#   CI:     the PRIVACY_DENYLIST repository secret (one term per line)
#   local:  private/denylist.txt (git-ignored)
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

fail=0
report() { echo "::error::privacy-scan: $1"; fail=1; }

generic=(
  '[A-Za-z]:\\+Users\\+[^%\\]'                       # absolute Windows user path
  '/(Users|home)/[a-z][A-Za-z0-9._-]*/'              # absolute macOS/Linux home path
  '[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}'  # email address
  '([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}'               # Bluetooth / MAC address
  'IMEI[^A-Za-z]{0,3}[0-9]{8}'                       # IMEI
  '-----BEGIN [A-Z ]*PRIVATE KEY-----'
  'gh[pousr]_[A-Za-z0-9]{30,}'
  'AKIA[0-9A-Z]{16}'
)
allow='users\.noreply\.github\.com|noreply@anthropic\.com|noreply@github\.com|AA:BB:CC:DD:EE:FF|00:00:00:00:00:00'

terms=()
if [[ -n "${PRIVACY_DENYLIST:-}" ]]; then mapfile -t -O "${#terms[@]}" terms <<<"$PRIVACY_DENYLIST"; fi
if [[ -f private/denylist.txt ]]; then mapfile -t -O "${#terms[@]}" terms < private/denylist.txt; fi

scan() { # $1 = label, stdin = text with "file:line:" prefixes
  local text; text=$(cat)
  for p in "${generic[@]}"; do
    # Print only where, never the matching text: the CI log is public.
    hits=$(grep -E -e "$p" <<<"$text" | grep -Ev "$allow" | cut -d: -f1,2 | sort -u | tr '\n' ' ' || true)
    if [[ -n "$hits" ]]; then report "$1: generic pattern '$p' at: $hits"; fi
  done
  for t in "${terms[@]}"; do
    t="${t%$'\r'}"; [[ -z "$t" || "$t" == \#* ]] && continue
    # Never print the term or the matching line: the CI log is public.
    hits=$(grep -F -i -e "$t" <<<"$text" | cut -d: -f1,2 | sort -u | tr '\n' ' ' || true)
    if [[ -n "$hits" ]]; then report "$1: deny-listed term at: $hits"; fi
  done
  return 0
}

scan "tracked files" < <(git ls-files -z | grep -zv '^tools/privacy-scan\.sh$' | xargs -0 grep -I -n -H -e '' 2>/dev/null)

if [[ "${1:-}" == "--stdin" ]]; then
  scan "commit/PR text" < <(awk '{print "message:" NR ":" $0}')
fi

if [[ $fail -ne 0 ]]; then
  echo "Personal or identifying data found. See CONTRIBUTING.md (Nothing personal, ever)." >&2
  exit 1
fi
echo "privacy-scan: clean (${#terms[@]} private terms checked)"
