# Docker verification worker

The standalone worker runs one approved verification at a time. See [single-host installation and job submission](../deploy/worker/README.md). The backend has no Docker socket. Its PostgreSQL database stays external. A repository may request an isolated, disposable test database. The current approval flow does not enqueue jobs automatically.

## Worker policy and EC2 deployment

Every fix run needs a human approval. The backend publishes the committed email approval in a directory that the worker can only read. The worker checks the run ID, incident, project and one-hour start window. It consumes the approval once before the baseline. A busy submission or invalid manifest does not consume the grant. A failed run needs a new human approval before another attempt.

The worker validates the baseline manifest automatically on every run. It resolves only server-managed image aliases and executes approved command templates as argument lists. Even an allowed command such as `npm test` executes repository-controlled code. Treat the entire checkout as untrusted.

- Use the dedicated rootless daemon and gVisor on the same EC2 host for reviewed projects. Keep backend credentials, cloud secrets and the system daemon inaccessible to the worker account.
- Disable [instance metadata](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/configuring-IMDS-new-instances.html) when the host does not require it. The worker firewall denies host-side IP traffic for its UID, including metadata and the external database.
- Preload reviewed runtime and service digests in the worker image. The worker uses `--pull=never`. Require Docker support for [isolated bridge gateway mode](https://docs.docker.com/engine/network/port-publishing/#gateway-modes). Test host and metadata isolation on the actual deployment before enabling jobs.

Place `red-green.agent.yml` at the repository root. Quote numeric and boolean environment strings. Use generated credentials only.

```yaml
version: 1
runtime: {image: 'java:25'}
workspace: {source_root: src/main/java, test_root: src/test/java}
generators:
  password: {type: random, length: 24}
  jwt: {type: base64, bytes: 64}
services:
  db:
    image: postgres:16
    env:
      POSTGRES_DB: testdb
      POSTGRES_USER: app
      POSTGRES_PASSWORD: ${{ generators.password }}
env:
  SPRING_DATASOURCE_URL: jdbc:postgresql://db:5432/testdb
  SPRING_DATASOURCE_USERNAME: app
  SPRING_DATASOURCE_PASSWORD: ${{ generators.password }}
  JWT_SECRET: ${{ generators.jwt }}
commands:
  test: ./gradlew test
  test_single: './gradlew test --tests "{test}"'
```

| Alias | Private ports | Required environment |
| --- | --- | --- |
| postgres:16 | 5432 | POSTGRES_PASSWORD |
| mysql:8.4 | 3306 | MYSQL_ROOT_PASSWORD |
| mongo:8 | 27017 | none |
| redis:7 | 6379 | none |
| mailpit | 1025 SMTP, 8025 HTTP | none |
| minio | 9000 | MINIO_ROOT_USER, MINIO_ROOT_PASSWORD |

The service key is its DNS name. Omit services for standalone tests. Omit `permissions` or use an empty map or `{write: false}`. Instructions are untrusted metadata capped at 4096 characters. The manifest is limited to 64 KiB, six services, 32 generators (16–1024 characters or bytes) and 64 variables per environment. Use generated references for password, secret and token variables. Service environment keys are limited to database names, users and credentials defined in `ManifestPolicy`. Mailpit and Redis accept no overrides. Runtime variables cannot override reserved loader, shell or toolchain settings.

## Runtimes and test commands

Choose a `runtime.image` alias and a matching pair of test templates from the worker allowlist. Arbitrary scripts, shell operators and extra flags are rejected. The examples below assume the named tools and project dependencies are available offline. A language image provides its toolchain. Third-party test packages and build plugins may require a custom image or vendored dependencies.

| Runtime aliases | Example suite | Example single test |
| --- | --- | --- |
| `java:17`, `java:21`, `java:25`, `gradle:9` (JDK 21) | `./gradlew test` | `./gradlew test --tests {test}` |
| `maven:3.9` (JDK 21) | `mvn -o test` | `mvn -o -Dtest={test} test` |
| `scala:3` | `sbt test` | `sbt testOnly {test}` |
| `python:3.12`, `python:3.13`, `python:3.13-slim`, `python:3.14` | `python -m pytest` | `python -m pytest {test}` |
| `node:22`, `node:22-slim`, `node:24` | `npm test` | `npm test -- {test}` |
| `bun:1` | `bun test` | `bun test {test}` |
| `deno:2` | `deno test` | `deno test {test}` |
| `go:1.25`, `go:1.26` | `go test ./...` | `go test ./... -run {test}` |
| `rust:1` | `cargo test --offline` | `cargo test --offline {test}` |
| `dotnet:8`, `dotnet:10` | `dotnet test` | `dotnet test --filter {test}` |
| `ruby:3.4` | `bundle exec rspec` | `bundle exec rspec {test}` |
| `php:8.4` | `vendor/bin/phpunit` | `vendor/bin/phpunit --filter {test}` |
| `gcc:15` (C/C++) | `./tests` | `./tests --gtest_filter={test}` |
| `swift:6.1` | `swift test` | `swift test --filter {test}` |
| `elixir:1.18` | `mix test` | `mix test {test}` |
| `dart:3` | `dart test` | `dart test {test}` |
| `perl:5` | `prove -r t` | `prove {test}` |
| `r:4.5` | `Rscript tests/all.R` | `Rscript {test}` |
| `haskell:9` | `cabal test` | `cabal test {test}` |

Use `{test}`, `"{test}"` or `'{test}'` as a single argument, or append the bare placeholder to a flag such as `--filter={test}`. RedGreen passes the selector as a positional argument. Examples include `tests/test_cart.py::TestCart::test_total[large order]`, `src/cart.test.ts`, `^TestCart$/empty` and `spec/cart_spec.rb:42`. Selectors cannot begin with a dash or contain control characters. For Jest, Vitest, Mocha, JUnit, TestNG, Kotlin, xUnit or NUnit, choose the project's existing runner and filter syntax.

### Server-managed toolchains

In `/etc/redgreen-worker/policy.properties`, add aliases or replace built-in pins. Escape colons in property keys. Review replacement images before changing a pin because existing manifests refer to aliases.

```properties
runtime.python\:pytest=registry.example.org/team/pytest@sha256:<64 lowercase hex characters>
```

Use `runtime: {image: 'python:pytest'}` in the repository. Raw registry references and floating tags cannot be supplied by the repository. Worker images need Linux, `/bin/sh`, `sleep infinity`, writable access to the copied workspace and Bash with TCP redirection when services are requested.

## Agent tools

The backend uses Spring AI ChatClientAgent with separate tools for each role. Red calls `stageRegression(path, content, selector, expectedFailure)`. Green calls `stageSource(path, content)`. Configure a model deployment that supports function calling. Each tool stages one candidate in memory and returns directly. The controller validates it, sends the file overlay to the worker and decides which tests must run. Free-form text cannot change files. No agent receives a shell, Git credentials, Docker access or a publication tool.

## Execution

1. Run the full suite and retain its exit status.
2. Generate a new regression test under the test root. Require exit 1, an expected diagnostic substring and a failure indicator. Reject common compilation or discovery errors. Retry up to three times, then stop if reproduction failed. Freeze the first reproducing test.
3. Allow up to three single-file source replacements. Each attempt starts from the original source and frozen test. Retry when the selector or suite fails.
4. Require a passing full suite even if baseline failed.

Each step gets a new internal network, service data and workspace. Optional `commands.setup` and `commands.build` run as separate processes before each test. Use the exact setup and build templates in `ManifestPolicy`, for example `npm ci --offline` and `npm run build`. Create fixtures in the tests. Each command has ten minutes. Startup and setup errors abort verification. The automatic path returns the exit code and up to 16 KiB of combined output per test command. Failure matching is heuristic. Choose a runner that prints the failure and returns a nonzero status when no tests match. Manual snapshots still use the original one-shot exit-code checks.

The backend fetches default-branch history, checks out the incident commit (branch tip if missing), and rejects unrelated commits. It sends a filtered snapshot to the worker, capped at 30,000 files and 256 MiB. Each subsequent phase sends at most two changed files. The model receives sanitized incident details, runner diagnostics and up to 20 production source files totaling 60,000 characters, prioritizing filenames in the incident. Unsupported paths, symlinks, missing offline dependencies, truncated diagnostics or omitted source context may prevent a fix. Inspect generated changes before merging.

Use an isolated Linux Docker worker with the Docker CLI. Review and provision the digest pins in `RuntimeCatalog` and `SandboxCatalog` before deployment. Missing images fail startup. Supply dependencies offline or provision a reviewed runtime image with a populated cache. For example, Gradle wrapper builds need the Gradle distribution as well as project dependencies.

Keep the daemon and worker temporary directory private. Docker administrators can inspect container environments. The runner has no host bind mount or Docker socket. Test output stays out of worker logs. The launcher removes leftover labelled containers, anonymous volumes and networks under the run lock. Run the opt-in Java, Python and Node integration tests with `REDGREEN_DOCKER_TEST=true` and the Gradle test filter `*DockerSmokeTest` on a test daemon with runsc and the pinned images preloaded.
