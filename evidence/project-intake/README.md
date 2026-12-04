# ZIP project intake verification

ZIP and selected-file requests use the same multipart admission lease, analyzer deadlines, inventory and report schema. Archive handling checks compressed and expanded sizes, counts, compression ratio, CRC, normalized paths, entry types and nested archive markers in memory. See the [API limits](../../api/api-design.md#zip-project-intake).

- Java 17: 45 focused tests; clean verification passed 562 tests across 48 suites with zero failures, errors or skips.
- Frontend: nine tests, dependency installation and production build passed.
- Packaged API and browser: the production smoke test returned `ZIP_ARCHIVE` with nested paths visible, while multipart analysis and report export continued to work. No browser JavaScript or request failures.
- Archive tests cover rejected paths, duplicate paths and directory conflicts, link entries, nested formats, ratio/size/count bounds, unreadable input and valid binary inventory. No entries are written to disk by the reader.

Public GitHub repository intake is deferred. It would need independent download, redirect and revision-verification controls.
