# Changelog

All notable changes to this project are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
- `tide-core`: single-node `Gcra` kernel — exact, O(1), thread-safe, allocation-free on the hot path,
  charging admissions in cost units with a configurable burst tolerance.
- Project scaffolding: Maven multi-module build, CI, contribution and security policies, and the full
  design document in `docs/DESIGN.md`.

[Unreleased]: https://github.com/dataheadless/tide-ratelimit/commits/main
