# Report export verification

The browser exports a versioned JSON projection of the result already returned by the API. It keeps project coverage, inventory, recommendations and advisory provenance, and omits uploaded contents, masked evidence, submitted URLs and response header values. Output is limited to 4 MiB. PDF export is deferred.

`npm test` passed all nine tests (six scoring and three export cases). `npm ci`, the production frontend build, and backend JAR packaging passed. The [browser smoke](../../frontend/tests/smoke.py) opened the actual download and checked its analysis type, status, coverage, score state, findings and inventory against the displayed analysis. Backend sources are unchanged from the 551-test baseline.
