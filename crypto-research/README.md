# crypto-research

Runs the registered crypto test ([docs/CRYPTO-C1-TEST.md](../docs/CRYPTO-C1-TEST.md)) on files of old prices. No network code, no account, no order code, and nothing shared with the bots.

```
scripts/crypto-download.sh                      # on the Mac: about 10 GB, four small files are kept
cd crypto-research && mvn package
java -cp target/classes nz.co.ksktech.crypto.Main check C1 PRICES RESULTS
java -cp target/classes nz.co.ksktech.crypto.Main step0 C1 PRICES RESULTS
java -cp target/classes nz.co.ksktech.crypto.Main run   C1 PRICES RESULTS   # once: a second time is refused. The same for C2 and C3
python3 second-opinion/again.py PRICES/kraken C1 C2 C3                    # the same rules, written again independently
./export.sh PRICES RESULTS SUMMARY.md TIGER_RESULT.txt crypto-review-export.zip
```

- `Registered.java` holds every fixed figure; a test compares it with the page. There are three strategies and no way to pass other settings.
- Tests: `mvn test`, and `scripts/crypto-download-test.sh`.
- The candle files stay out of Git and out of the export. Kraken states no licence for them. The export has their source and checksums instead.
