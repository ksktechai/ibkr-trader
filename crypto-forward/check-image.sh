#!/usr/bin/env bash
# Builds the image and tries it without starting the simulator. Usage: crypto-forward/check-image.sh [JOURNAL]
# No approval is given anywhere here, and the containers have no network. It uses its own test storage and takes that away at the end.
set -uo pipefail
journal="${1:+$(cd "$(dirname "$1")" && pwd)/$(basename "$1")}"
cd "$(dirname "$0")/.."
image=taihoro-crypto-forward-check; store="taihoro-crypto-forward-check-$$"; bad=0
say() { if [ "$1" = 0 ]; then echo "OK    $2"; else echo "WRONG $2"; bad=1; fi; }
inside() { docker run --rm --network none --read-only --tmpfs /tmp --cap-drop ALL --security-opt no-new-privileges:true -v "$store:/data" "$@"; }
docker build -q -f crypto-forward/Dockerfile -t "$image" . >/dev/null; r=$?; say $r "the image builds, with all tests"; [ $r = 0 ] || exit 1
docker volume create "$store" >/dev/null || exit 1
trap 'docker volume rm "$store" >/dev/null 2>&1' EXIT
out="$(inside -e CRYPTO_FORWARD_APPROVED=no "$image" run /data 2>&1)"; r=$?
[ $r != 0 ] && grep -q "approval" <<<"$out"; say $? "without the approval it refuses to start"
[ -z "$(inside --entrypoint ls "$image" -A /data)" ]; say $? "and it writes nothing"
[ "$(inside --entrypoint id "$image" -u)" = 1001 ]; say $? "it doesn't run as root"
inside --entrypoint sh "$image" -c 'echo kept > /data/try'; say $? "it can write its storage"
[ "$(inside --entrypoint cat "$image" /data/try)" = kept ]; say $? "a new container finds what the last one wrote"
if inside --entrypoint sh "$image" -c 'echo x > /app/try' 2>/dev/null; then say 1 "it can't write anywhere else"; else say 0 "it can't write anywhere else"; fi
if [ -n "$journal" ]; then
  inside -i --entrypoint sh "$image" -c 'cat > /data/journal.jsonl' <"$journal"
  a="$(inside "$image" audit /data/journal.jsonl 2>/dev/null)"; b="$(inside "$image" audit /data/journal.jsonl 2>/dev/null)"
  [ "$a" = "$b" ] && grep -q "all the same" <<<"$a"; say $? "a journal in the storage reads the same in two containers: $a"
fi
[ $bad = 0 ] && echo "IMAGE OK. The simulator was not started." || echo "IMAGE: something is wrong, see above. The simulator was not started."
exit $bad
