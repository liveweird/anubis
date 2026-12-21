# `conformance/v1` contract fixtures (the runner's side)

`CONTRACT.md` and the four fixtures Anubis uses, `due.json` (6.8), `results-request.json`, `results-request-not-applicable.json`
(A-CR-1) and `results-response.json` (6.9), are copied **verbatim** from Toadie's
`server/src/test/resources/conformance-contract/v1/` (byte-identical with Hammurabi's copy). The copy is from **Hammurabi 1.9.3
and Toadie 2.52.0**, 2026-12-07 (it includes A-CR-1, the `NOT_APPLICABLE` verdict); `CONTRACT.md` is Hammurabi's `ffe630b`
(the same contract, its A-CR-1 header line naming Toadie 2.52.0). Since 2026-12-21 `CONTRACT.md` also has T-CR-13 and T-CR-14 (Toadie
2.90.0; no fixture changed). Anubis is a runner, so it needs only 6.8 and 6.9; the other fixtures stay with Toadie and Hammurabi.

- **Do not edit a fixture to make a test pass.** A changed fixture is a contract change: a change request to the user, who
  coordinates the repositories, and the files change byte-identical everywhere.
- The Anubis client must produce `results-request.json` and `results-request-not-applicable.json` and parse `due.json` and
  `results-response.json`, against Anubis's own in-process fake Toadie (`FakeToadie`), which answers from these files.
