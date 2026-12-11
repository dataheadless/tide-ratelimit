# Contributing to Tide

Thanks for your interest. Tide is early and experimental, so the most valuable contributions right now are
ideas, design review, and help proving (or disproving) the overshoot bound. Code is welcome too.

## Ground rules

- Be respectful. This project follows the [Contributor Covenant](CODE_OF_CONDUCT.md).
- Discuss non-trivial changes in an [issue](https://github.com/dataheadless/tide-ratelimit/issues) first, so
  effort isn't wasted on a direction that won't merge.
- Security issues go through [SECURITY.md](SECURITY.md), never a public issue.

## Development setup

You need **JDK 21+** and **Maven**.

```bash
git clone https://github.com/dataheadless/tide-ratelimit.git
cd tide-ratelimit
mvn -B verify        # compiles everything and runs the tests
```

## Workflow

1. Fork the repo and create a branch from `main`: `git checkout -b feat/short-description`.
2. Make your change. Keep the request-path (`tide-core`) allocation-free and dependency-free.
3. Add or update tests. `mvn -B verify` must pass.
4. Open a pull request against `main` and fill in the template.

We use **squash merges**, so your PR becomes one clean commit on `main`.

## Commit messages

Please follow [Conventional Commits](https://www.conventionalcommits.org/):

```
feat: add demand-proportional share calculation
fix: correct GCRA tolerance when burst equals rate
docs: clarify cost-unit semantics in the README
test: cover retryAfterNanos on an idle limiter
```

This keeps history readable and lets us generate the changelog automatically.

## Code style

- Standard Java conventions, 4-space indent (see `.editorconfig`).
- Every public type and method gets a Javadoc comment.
- Prefer small, focused classes; the core kernel stays pure and testable against a virtual clock.

## What makes a change easy to accept

- It has tests.
- It doesn't add a dependency to `tide-core`.
- It doesn't regress hot-path allocation or latency.
- The design rationale is written down (in the PR, an issue, or `docs/`).
