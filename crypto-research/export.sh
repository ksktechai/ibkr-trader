#!/usr/bin/env bash
# Packs crypto-review-export.zip. Usage: export.sh PRICES RESULTS SUMMARY.md TIGER_RESULT.txt|none OUT.zip [FIRST_C1_RUN]
set -euo pipefail
prices="$(cd "$1" && pwd)"; results="$(cd "$2" && pwd)"; summary="$3"; tiger="$4"; out="$5"; first="${6:-}"
here="$(cd "$(dirname "$0")" && pwd)"; repo="$(dirname "$here")"
[ -z "$(git -C "$repo" status --porcelain -- crypto-research docs)" ] || { echo "Commit first: the export names the commit" >&2; exit 1; }
[ -e "$results/c1/RESULT.md" ] && [ -e "$results/c2/RESULT.md" ] && [ -e "$results/c3/RESULT.md" ] || { echo "No result yet" >&2; exit 1; }
t="$(mktemp -d)"; trap 'rm -rf "$t"' EXIT; x="$t/crypto-review-export"
mkdir -p "$x"/{specification,data,results,source,tiger}
cp "$summary" "$x/SUMMARY.md"
cp "$repo"/docs/CRYPTO-*.md "$here/src/main/java/nz/co/ksktech/crypto/Registered.java" "$x/specification/"
cp "$results/price-check.txt" "$x/data/"
for s in kraken binance; do [ -e "$prices/$s/SOURCE.txt" ] && cp "$prices/$s/SOURCE.txt" "$x/data/SOURCE-$s.txt"; done
cp "$prices/CHECKSUMS.txt" "$x/data/"
cp "$results"/step0-*.md "$x/results/"; cp -R "$results/c1" "$results/c2" "$results/c3" "$x/results/"
[ -z "$first" ] || cp -R "$first" "$x/results/c1-first-run-before-repair"
(cd "$repo" && git archive HEAD crypto-research scripts/crypto-download.sh scripts/crypto-download-test.sh) | tar -x -C "$x/source"
if [ "$tiger" = none ]; then echo "The read-only check has not been run yet." >"$x/tiger/tiger-capability-result.txt"
else sed -E 's/(^|[^0-9.])[0-9]{14,}($|[^0-9])/\1***\2/g; s/U[0-9]{6,}/***/g' "$tiger" >"$x/tiger/tiger-capability-result.txt"; fi
{ echo "# Manifest"; echo
  echo "Commit \`$(git -C "$repo" rev-parse HEAD)\`, packed $(date -u +%Y-%m-%dT%H:%MZ)."; echo
  echo "The rules were registered in this commit, before any price: \`$(git -C "$repo" log --diff-filter=A --format='%h, %cI' -- docs/CRYPTO-C1-TEST.md | tail -1)\`."; echo
  echo "Changes to the rules page, the fixed figures or the rules' code since then:"; echo
  git -C "$repo" log --format='- `%h` %cI %s' -- docs/CRYPTO-C1-TEST.md crypto-research/src/main/java/nz/co/ksktech/crypto/Registered.java crypto-research/src/main/java/nz/co/ksktech/crypto/Rule.java; echo
  echo "Candle files aren't included (Kraken states no licence). Their sources and checksums are in \`data/\`."; echo
  echo "| File | SHA-256 |"; echo "|---|---|"
  (cd "$x" && find . -type f ! -name MANIFEST.md | sort | sed 's#^\./##' | while read -r f; do echo "| $f | $(sha256sum "$f" | cut -d' ' -f1) |"; done); } >"$x/MANIFEST.md"
! grep -rIlE 'BEGIN [A-Z ]*PRIVATE KEY|private_key_pk' "$x" | grep -v export.sh || { echo "STOPPED: something looks like a key" >&2; exit 1; }
rm -f "$out"; o="$(cd "$(dirname "$out")" && pwd)/$(basename "$out")"; (cd "$t" && zip -qr "$o" crypto-review-export); echo "$o"
