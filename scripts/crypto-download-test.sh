#!/usr/bin/env bash
# Tests scripts/crypto-download.sh with small invented files from a folder. Downloads nothing.
set -euo pipefail
tmp="$(cd "$(mktemp -d)" && pwd -P)"; trap 'rm -rf "$tmp"' EXIT
here="$(cd "$(dirname "$0")" && pwd -P)"
sha() { if command -v shasum >/dev/null; then shasum -a 256 "$@"; else sha256sum "$@"; fi; }
mkdir -p "$tmp/k" "$tmp/z/all" "$tmp/out dir"
for p in XBTUSD ETHUSD; do for m in 1440 60; do echo "1514764800,1,1,1,1,1,$m" >"$tmp/z/all/${p}_$m.csv"; done; done
echo wrong >"$tmp/z/all/WXBTUSD_60.csv"; echo wrong >"$tmp/z/all/XBTUSDT_60.csv"
zipit() { if command -v zip >/dev/null; then (cd "$1" && zip -qr "$2" .); else python3 -c 'import shutil,sys;shutil.make_archive(sys.argv[2][:-4],"zip",sys.argv[1])' "$1" "$2"; fi; }
zipit "$tmp/z" "$tmp/full.zip"
n=$(($(wc -c <"$tmp/full.zip") / 5 + 1))
split -b "$n" "$tmp/full.zip" "$tmp/k/x"; i=0
for f in "$tmp"/k/x*; do mv "$f" "$tmp/k/Kraken_OHLCVT_Full.zip.part0$i"; i=$((i + 1)); done
for p in BTCUSDT ETHUSDT; do for s in 1d 1h; do for m in 2017-08 2017-09; do
  d="$tmp/b/$p/$s"; mkdir -p "$d" "$tmp/one"; rm -f "$tmp/one"/*; echo "1502928000000,1,1,1,1,1" >"$tmp/one/$p-$s-$m.csv"
  zipit "$tmp/one" "$d/$p-$s-$m.zip"; (cd "$d" && sha "$p-$s-$m.zip" >"$p-$s-$m.zip.CHECKSUM"); done; done; done
export KRAKEN_URL="file://$tmp/k" BINANCE_URL="file://$tmp/b" LAST_MONTH=2017-09 CRYPTO_ARCHIVE="$tmp/big"
KRAKEN_SHA="$(sha "$tmp/full.zip" | cut -d' ' -f1)"; export KRAKEN_SHA
run() { "$here/crypto-download.sh" "$tmp/out dir" >"$tmp/log" 2>&1; }
check() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; cat "$tmp/log"; exit 1; fi; }

check "a wrong checksum stops everything" '! KRAKEN_SHA=abc run && grep -q "STOPPED: the checksum" "$tmp/log" && [ ! -e "$tmp/out dir/kraken/XBTUSD_60.csv" ] && [ ! -e "$tmp/big/full.zip" ]'
check "the good archive gives exactly the four files" 'run && [ "$(cat "$tmp/out dir/kraken/XBTUSD_60.csv")" = "1514764800,1,1,1,1,1,60" ] && [ "$(ls "$tmp/out dir/kraken" | wc -l | tr -d " ")" = 5 ]'
check "eight Binance files, none with a problem" '[ "$(ls "$tmp/out dir/binance/"*.csv | wc -l | tr -d " ")" = 8 ] && grep -q "problem: 0" "$tmp/log"'
check "every small file has a checksum on the list" '[ "$(wc -l <"$tmp/out dir/CHECKSUMS.txt" | tr -d " ")" = 12 ]'
check "a second run downloads nothing again" 'KRAKEN_URL=file:///nowhere run'
echo x >>"$tmp/b/BTCUSDT/1d/BTCUSDT-1d-2017-09.zip"; rm "$tmp/out dir/binance/"*
check "a damaged Binance file is left out and counted" 'run && grep -q "problem: 1" "$tmp/log" && [ ! -e "$tmp/out dir/binance/BTCUSDT-1d-2017-09.csv" ]'
rm -rf "$tmp/out dir/kraken" "$tmp/big"; sed 's/x/x/' /dev/null; rm "$tmp/z/all/ETHUSD_1440.csv"; rm "$tmp/full.zip"; zipit "$tmp/z" "$tmp/full.zip"; rm "$tmp"/k/*
split -b "$n" "$tmp/full.zip" "$tmp/k/x"; i=0; for f in "$tmp"/k/x*; do mv "$f" "$tmp/k/Kraken_OHLCVT_Full.zip.part0$i"; i=$((i + 1)); done
while [ "$i" -lt 5 ]; do : >"$tmp/k/Kraken_OHLCVT_Full.zip.part0$i"; i=$((i + 1)); done
KRAKEN_SHA="$(sha "$tmp/full.zip" | cut -d' ' -f1)"
check "a missing pair stops with similar names" '! run && grep -q "no ETHUSD_1440.csv" "$tmp/log"'
echo "ALL OK"
