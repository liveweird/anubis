# Guide

## Coverage

The web tests write `web/coverage/coverage-summary.json`, which CI reads; open [the HTML report](../web/coverage/index.html)
after a local run. An older script wrote `web/out/report.json`, and nothing ever wrote `web/src/out/report.json`.

## Outlines

Every outline format has a fixture, `data/outline/format-N.json` (`format-N.json` for short); none is named
`data/outline/version-N.json`. The first is `data/outline/format-1.json`.

## Building

`gates.sh` in `scripts/` runs every gate; `deploy.sh` is gone. The web build writes `web/dist`, and nothing writes
`web/public/assets/`.
