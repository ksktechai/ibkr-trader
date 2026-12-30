#!/usr/bin/env bash
# Packs the C2 forward simulator for an independent review. Usage: export.sh PRICES SUMMARY.md OUT.zip   (PRICES as made by scripts/crypto-download.sh; LOOK=folder adds the saved answers of a look, REVIEW=folder more evidence, SINCE=commit the changes since then)
set -euo pipefail
prices="$(cd "$1" && pwd)"; summary="$(realpath "$2")"; out="$(realpath -m "$3")"
here="$(cd "$(dirname "$0")" && pwd)"; repo="$(dirname "$here")"; base="${BASE:-research/crypto-c1}"
[ -z "$(git -C "$repo" status --porcelain)" ] || { echo "Commit first: the package names the commit" >&2; exit 1; }
t="$(mktemp -d)"; trap 'rm -rf "$t"' EXIT; x="$t/c2-forward-review"; mkdir -p "$x"/{source,evidence,replay,demo-invented-prices}
cd "$here"; mvn -B clean package 2>&1 | grep -E "Running|Tests run|BUILD|ERROR" >"$x/evidence/test-output.txt"
mkdir -p "$x/evidence/test-reports"; cp target/surefire-reports/*.txt "$x/evidence/test-reports/"
J=(java -cp "target/crypto-forward.jar:target/lib/*" nz.co.ksktech.cryptoforward.Main)
"${J[@]}" replay "$prices" "$x/replay" 2>/dev/null | tee "$x/evidence/replay-output.txt"
demo="$(ls -d target/demo/run-*)"; cp -R "$demo"/. "$x/demo-invented-prices/"
for j in replay demo-invented-prices; do
  { echo "== $j"; echo "-- Java"; "${J[@]}" audit "$x/$j/journal.jsonl" 2>/dev/null; echo "-- Python, written apart"; python3 second-opinion/check_journal.py "$x/$j/journal.jsonl"; } | tee -a "$x/evidence/checked-again.txt"
done
"${J[@]}" export "$x/replay/journal.jsonl" "$t/again" >/dev/null 2>&1; diff -r "$x/replay/tables" "$t/again" && echo "The tables made again from the journal are identical." | tee -a "$x/evidence/checked-again.txt"
"${J[@]}" small "$x/demo-invented-prices/journal.jsonl" "$x/demo-invented-prices/raw" "$t/small" >/dev/null; diff -r "$x/demo-invented-prices/small-offers" "$t/small" && echo "The page about small offers made again from the journal is identical." | tee -a "$x/evidence/checked-again.txt"
{ echo "Every address the program can ask:"; grep -A3 'ALLOWED = ' src/main/java/nz/co/ksktech/cryptoforward/PublicHttp.java; echo; echo "Lines that open or send anything:"; grep -nE 'client\.send|\.GET\(\)|POST|PUT|DELETE' -r src/main/java || true; echo; echo "Lines that read the environment:"; grep -rn getenv src/main/java; } >"$x/evidence/ways-out.txt"
cp "$summary" "$x/SUMMARY.md"; cp README.md "$x/RUNBOOK.md"; cp Dockerfile docker-compose.yml "$x/source/"
cp "$repo"/docs/CRYPTO-C1-TEST.md "$repo"/docs/CRYPTO-C2-C3-RESULT.md "$repo"/docs/CRYPTO-C2-FORWARD.md "$x/source/"
if [ -n "${LOOK:-}" ]; then mkdir "$x/look-real-prices"; cp -R "$LOOK"/. "$x/look-real-prices/"; fi
if [ -n "${REVIEW:-}" ]; then cp -R "$REVIEW"/. "$x/evidence/"; fi
if [ -n "${SINCE:-}" ]; then git -C "$repo" diff "$SINCE"..HEAD >"$x/source/changes-since-$SINCE.diff"; fi
if [ -d target/outage ]; then cp -R target/outage "$x/evidence/outage-nights-invented-prices"; for j in target/outage/*.jsonl; do { echo "== $j"; python3 second-opinion/check_journal.py "$j"; } | tee -a "$x/evidence/checked-again.txt"; done; fi
cp "$prices/CHECKSUMS.txt" "$x/replay/PRICE-FILES-SHA256.txt"
git -C "$repo" diff "$base"...HEAD >"$x/source/changes.diff"; git -C "$repo" diff --stat "$base"...HEAD >"$x/source/changes.txt"
(cd "$repo" && git archive HEAD crypto-forward crypto-research) | tar -x -C "$x/source"
{ echo "# Manifest"; echo; echo "Commit \`$(git -C "$repo" rev-parse HEAD)\`, compared with \`$base\` at \`$(git -C "$repo" merge-base "$base" HEAD)\`, packed $(date -u +%Y-%m-%dT%H:%MZ)."; echo
  echo "Commits:"; echo; git -C "$repo" log --format='- `%h` %cI %s' "$base"..HEAD; echo; echo "| File | SHA-256 |"; echo "|---|---|"
  (cd "$x" && find . -type f ! -name MANIFEST.md | sort | sed 's#^\./##' | while read -r f; do echo "| $f | $(sha256sum "$f" | cut -d' ' -f1) |"; done); } >"$x/MANIFEST.md"
rm -f "$out"; (cd "$t" && zip -qr "$out" c2-forward-review); echo "$out"
