#!/usr/bin/env bash
# Downloads old bitcoin and ether prices for the crypto test (docs/CRYPTO-C1-TEST.md). Public files, no account, no key.
# Kraken's whole archive is about 10 GB; only four small files are taken from it. Can be stopped and started again.
# Usage: crypto-download.sh [FOLDER FOR THE SMALL FILES]    CRYPTO_ARCHIVE = folder for the big files
set -euo pipefail
export LC_ALL=C
to="${1:-$HOME/google-ai/taihoro-trader/reports/crypto-data}"
big="${CRYPTO_ARCHIVE:-$HOME/google-ai/taihoro-prices/kraken-archive}"
kraken="${KRAKEN_URL:-https://assets.kraken.com/marketing/institutions}"
binance="${BINANCE_URL:-https://data.binance.vision/data/spot/monthly/klines}"
want="${KRAKEN_SHA:-bc273e9027470b07d790a7fa4df9bb43f0dfc527c20c6ecae48402e123e7b1c7}"   # published by Kraken for the joined file
last="${LAST_MONTH:-2026-09}"
mkdir -p "$to/kraken" "$to/binance" "$big"
if command -v shasum >/dev/null; then sha() { shasum -a 256 "$@"; }; else sha() { sha256sum "$@"; }; fi
get() { # url file: complete or not there at all
  [ -s "$2" ] && return 0
  curl -fL --retry 5 --retry-delay 5 -C - "${@:3}" -o "$2.part" "$1" && mv "$2.part" "$2"
}
names() { unzip -Z1 "$1" 2>/dev/null || tar -tf "$1"; }
one() { unzip -p "$1" "$2" 2>/dev/null || tar -xOf "$1" "$2"; }

if [ ! -s "$to/kraken/ETHUSD_60.csv" ]; then
  echo "1 of 2: Kraken, five parts of about 2 GB"
  for i in 0 1 2 3 4; do
    echo "part $((i + 1)) of 5"
    get "$kraken/Kraken_OHLCVT_Full.zip.part0$i" "$big/Kraken_OHLCVT_Full.zip.part0$i" --progress-bar
  done
  echo "Joining and checking (a few minutes)"
  got="$(cat "$big"/Kraken_OHLCVT_Full.zip.part0[0-4] | tee "$big/full.zip" | sha | cut -d' ' -f1)"
  if [ "$got" != "$want" ]; then
    rm -f "$big/full.zip"
    echo "STOPPED: the checksum isn't the one Kraken publishes. Delete $big and start again." >&2; exit 1
  fi
  echo "Checksum OK"
  names "$big/full.zip" >"$big/names.txt"
  for pair in XBTUSD ETHUSD; do
    for minutes in 1440 60; do
      name="$(grep -E "(^|/)${pair}_${minutes}\.csv$" "$big/names.txt" | head -1 || true)"
      if [ -z "$name" ]; then
        echo "STOPPED: no ${pair}_${minutes}.csv in the archive. Similar names:" >&2
        grep -iE '(XBT|BTC|ETH)USD_' "$big/names.txt" | head -20 >&2 || true; exit 1
      fi
      one "$big/full.zip" "$name" >"$to/kraken/new" && mv "$to/kraken/new" "$to/kraken/${pair}_${minutes}.csv"
    done
  done
  { echo "$kraken/Kraken_OHLCVT_Full.zip.part00 to part04, joined"; echo "sha256 $got (as published by Kraken)"
    echo "read $(date -u +%Y-%m-%dT%H:%MZ)"; } >"$to/kraken/SOURCE.txt"
  rm -f "$big/full.zip"
fi

echo "2 of 2: Binance, monthly files (second opinion only)"
problems=0; : >"$to/binance/new-source"
for pair in BTCUSDT ETHUSDT; do
  for size in 1d 1h; do
    y=2017; m=8
    while :; do
      month="$(printf '%d-%02d' "$y" "$m")"; f="$pair-$size-$month"; zip="$to/binance/$f.zip"
      if get "$binance/$pair/$size/$f.zip" "$zip" -sS && get "$binance/$pair/$size/$f.zip.CHECKSUM" "$zip.CHECKSUM" -sS; then
        s="$(sha "$zip" | cut -d' ' -f1)"
        if [ "$s" = "$(cut -d' ' -f1 "$zip.CHECKSUM")" ]; then
          one "$zip" "$f.csv" >"$to/binance/$f.csv"; echo "$s $f.zip" >>"$to/binance/new-source"
        else echo "wrong checksum: $f" >&2; rm -f "$zip" "$zip.CHECKSUM"; problems=$((problems + 1)); fi
      else echo "not available: $f" >&2; problems=$((problems + 1)); fi
      [ "$month" = "$last" ] && break
      m=$((m + 1)); [ "$m" = 13 ] && { m=1; y=$((y + 1)); }
    done
  done
done
{ echo "$binance, each file checked against Binance's own .CHECKSUM"; echo "read $(date -u +%Y-%m-%dT%H:%MZ)"; cat "$to/binance/new-source"; } >"$to/binance/SOURCE.txt"
rm -f "$to/binance/new-source"
(cd "$to" && sha kraken/*.csv binance/*.csv >CHECKSUMS.txt)
echo
wc -l "$to"/kraken/*.csv
echo "Binance files with a problem: $problems (the main test doesn't need them)"
echo "DONE. The small files are in $to. The big folder $big can be deleted once the test has run."
