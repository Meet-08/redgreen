# `red-green.agent.yml` Guide

Every target repository that uses RedGreen automated remediation must include a **`red-green.agent.yml`** file at the repository root.

> **Exact filename:** `red-green.agent.yml` (not `.agent.yml`).

RedGreen reads and validates this file strictly in the isolated worker (`AgentConfigParser` and `ManifestPolicy`) before executing any commands. Invalid keys, disallowed commands, YAML anchors, duplicate keys, or oversized manifests are rejected before the sandbox starts.

---

## Minimal Example

```yaml
version: 1
runtime:
  image: node:22
workspace:
  source_root: src
  test_root: tests
commands:
  test: node --test
  test_single: node --test {test}
```

---

## Schema Reference

Top-level keys are strictly limited to:

| Key | Required | Description |
|---|---|---|
| `version` | Yes | Must be integer `1`. |
| `runtime` | Yes | `{ image: <alias> }` — must match a built-in alias from `RuntimeCatalog` or a reviewed override in `/etc/redgreen-worker/policy.properties`. |
| `workspace` | Yes | `{ source_root: <path>, test_root: <path> }` — relative paths (or `.`) defining where RedGreen searches source files and writes new regression tests. |
| `commands` | Yes | Map containing `test` and `test_single` (required) and optional `setup` and `build`. Every command must match the allowlist exactly. |
| `generators` | No | Ephemeral random values injected into `env` / `services.<name>.env` at sandbox startup (max 32). |
| `services` | No | Sidecar containers started on the same isolated internal Docker network (max 6). |
| `env` | No | Non-reserved environment variables for the test runner container (max 64). |
| `permissions` | No | Empty or `{ write: false }`. |
| `instructions` | No | Optional plain-text repository notes passed to the Red/Green LLM prompts (max 4,096 chars). |

### YAML & Size Constraints

- Max file size: **64 KiB** (`65,536` bytes UTF-8)
- No YAML anchors or aliases (`&` / `*`)
- No duplicate keys
- Max nesting depth: **12**
- Snapshot transfer limits enforced by `WorkerSession`:
  - Max **30,000 files**
  - Max **256 MiB** total snapshot size
- Excluded automatically by `WorkspaceCopy`: `.git`, `.docker-data`, `.env`, `.env.*`, `*.pem`, and `red-green.agent.yml` (the manifest is validated separately and is not placed inside `/work`).
- Staged workspace files are made world-readable (`a+rX`) right before `docker cp` so `--cap-drop=ALL` containers can read `/work` even when the worker runs with `UMask=0077`.

---

## `workspace` Paths

Both `source_root` and `test_root` must be either `.` or a relative path matching `[a-zA-Z0-9_.-]+(/[a-zA-Z0-9_.-]+)*` (max 512 chars).

Forbidden path segments: `.`, `..`, `.git`, `.github`, `.docker-data`, `.env`.

Only files matching RedGreen's supported source extensions (`.java`, `.kt`, `.scala`, `.py`, `.js`, `.ts`, `.tsx`, `.jsx`, `.go`, `.rs`, `.rb`, `.php`, `.cs`, `.cpp`, `.c`, `.swift`, `.ex`, `.exs`, `.dart`, `.pl`, `.R`, `.hs`) are eligible for patches and regression tests.

---

## Built-in Runtimes (`RuntimeCatalog`)

The sandbox runs with **`--pull=never`**, so every runtime image you use must be preloaded (and digest-tagged) in the worker's rootless Docker/containerd store.

| Alias | Pinned Image |
|---|---|
| `java:25` | `eclipse-temurin@sha256:589ff4cc3f71aab462e7048a47a0d10edf57fbccde3fceea2281e610bf5880b4` |
| `java:21` | `eclipse-temurin@sha256:94b1944cddd1829ecf6adec6f7b0dd9eb8727320d91309cf053ee9429baf5630` |
| `java:17` | `eclipse-temurin@sha256:e1023fefc4dc08fe5d48911edd23a43534c131cd06565857761a6485c59066c4` |
| `maven:3.9` | `maven@sha256:99e61abcff91a9b1333463bd8451fb18495d6eba9250ac66a338b518f8278320` |
| `gradle:9` | `gradle@sha256:19299915aea1616dbc8d366516f60ca5f7c0d6f150b36146c9ba00bb801e2ed2` |
| `node:24` | `node@sha256:94e2ee3f505eff24c7ce2b866a6df9285f9652c42c9beefd1070ec3effc13e1f` |
| `node:22` | `node@sha256:9e8b1147e80ab337b0f2f41bfac690fea276ca07260da6131096cee403152d63` |
| `node:22-slim` | `node@sha256:c88745c2d38bc82ba20d2bdfdb18423b1d2b8968dbcfc6dbae140044ed14b31e` |
| `python:3.14` | `python@sha256:e49d39abd1c4bea92dcd5ef3fc2d7af4428bddae392507ab0e9fcca47dbe50d4` |
| `python:3.13` | `python@sha256:13fd93ea124518ab0c504b2eabd13e11d22706a958c82c0091b0399f22c2f82f` |
| `python:3.13-slim` | `python@sha256:e7eb637a371cde6969075753238611dfda78dc9eeea4b5790708ebf4f1addee7` |
| `python:3.12` | `python@sha256:1881c05f01b230414fa4b1fc23f0ac4890a34d1ebdfddbf8e06324dc0bf02ff3` |
| `go:1.26` | `golang@sha256:d82c8c8dab5c865232fec0667bc1d1e7796800739ec1cac0c9ba88dd744adeb0` |
| `go:1.25` | `golang@sha256:3b4a11519ad929d1e1d261a12cff056f0c85b735253d7d861346b9c6f8b36437` |
| `rust:1` | `rust@sha256:2c873f08f668851095c2df73442a1a3097ba696d5a3ad46b05b52b69cf6b2e19` |
| `ruby:3.4` | `ruby@sha256:be3c89fc9dc7303d785963dee26b0ce14a871bd5e935b97574e7c28e0cdc69b8` |
| `php:8.4` | `php@sha256:eec8e51a94704052a2f2bee0eac0338b2b7c232428c0a6cc5f7d3374165de4bf` |
| `dotnet:10` | `mcr.microsoft.com/dotnet/sdk@sha256:20ea3ff66cb468380b277c332b64cf816a385e44179a11f43fbd9385de4b0f60` |
| `dotnet:8` | `mcr.microsoft.com/dotnet/sdk@sha256:1b955f179b02df4f0eb5fadedaa898cbe44d620a64aab52eec72c8e91d1355b5` |
| `gcc:15` | `gcc@sha256:3a120d6c620cdd4d7d7a1e431383f78b33ceba3750b181343309219504f12bab` |
| `elixir:1.18` | `elixir@sha256:655f4e816c97653eba05f9f87b66c004ea55819854d4924c86bfc5236199cb5e` |
| `dart:3` | `dart@sha256:c2fab5fa611722bc911f4efb2f9d10d2460cd9ce78c47d3a84039833ddd258ef` |
| `bun:1` | `oven/bun@sha256:5093ee12bc622d7a9bff71ead39a6f248e68d4161646ed6a208daa9464464709` |
| `deno:2` | `denoland/deno@sha256:3ea71953ff50e3ff15c377ead1a8521f624e2f43d27713675a8bed7b33f166aa` |
| `perl:5` | `perl@sha256:d68f4532bfa2c4aa1fe36f8fb5fc7d03dcfa1f35f76aa9b704c1e6df7d457577` |
| `haskell:9` | `haskell@sha256:05069d994a5fcaff20070c0fac919fafa9be9a85b0128f68845c7401346c14f3` |
| `scala:3` | `sbtscala/scala-sbt@sha256:660e294c4c6229297284e0e575ebe947ee5bea979465f15426a7278655073418` |
| `swift:6.1` | `swift@sha256:2f011429ef0f255f22fab7f0860c613a669b7d770ac69d2477c8d76df724288e` |
| `r:4.5` | `r-base@sha256:fa1972f31def171b83e0911e947ab8b57db143f0fc8a67af4c0d5ac329041646` |

### Custom Runtime Overrides

To override an alias or register a pre-warmed image (for example, an image with pre-cached dependencies), add an entry to `/etc/redgreen-worker/policy.properties` (mode `0640`, `root:rgworker`). Escape colons in aliases with `\`:

```properties
runtime.rust\:1=your-registry/rust-cached@sha256:<64-hex-digest>
```

---

## Allowlisted Commands (`ManifestPolicy`)

The sandbox has **no internet access**, so commands must work completely offline. Arbitrary flags or shell commands are rejected.

### `commands.test` & `commands.test_single`

`test_single` must exactly match the paired template for `test` (quotes around `"{test}"` or `'{test}'` are normalized):

| `test` | Required `test_single` |
|---|---|
| `./gradlew test` | `./gradlew test --tests {test}` |
| `gradle test` | `gradle test --tests {test}` |
| `mvn test` | `mvn test -Dtest={test}` or `mvn -Dtest={test} test` |
| `mvn -o test` | `mvn -o test -Dtest={test}` or `mvn -o -Dtest={test} test` |
| `./mvnw test` | `./mvnw test -Dtest={test}` or `./mvnw -Dtest={test} test` |
| `sbt test` | `sbt testOnly {test}` |
| `pytest` | `pytest {test}` |
| `python -m pytest` | `python -m pytest {test}` |
| `python3 -m pytest` | `python3 -m pytest {test}` |
| `python -m unittest` | `python -m unittest {test}` |
| `python3 -m unittest` | `python3 -m unittest {test}` |
| `node --test` | `node --test {test}` |
| `npm test` | `npm test -- {test}` |
| `npm run test` | `npm run test -- {test}` |
| `pnpm test` | `pnpm test {test}` |
| `yarn test` | `yarn test {test}` |
| `bun test` | `bun test {test}` |
| `deno test` | `deno test {test}` |
| `go test ./...` | `go test ./... -run {test}` |
| `cargo test` | `cargo test {test}` |
| `cargo test --offline` | `cargo test --offline {test}` |
| `dotnet test` | `dotnet test --filter {test}` |
| `bundle exec rspec` | `bundle exec rspec {test}` |
| `vendor/bin/phpunit` | `vendor/bin/phpunit --filter {test}` |
| `./vendor/bin/phpunit` | `./vendor/bin/phpunit --filter {test}` |
| `./tests` | `./tests --gtest_filter={test}` |
| `swift test` | `swift test --filter {test}` |
| `mix test` | `mix test {test}` |
| `dart test` | `dart test {test}` |
| `prove -r t` | `prove {test}` |
| `Rscript tests/all.R` | `Rscript {test}` |
| `cabal test` | `cabal test {test}` |

`{test}` selectors are validated by `WorkerSession.validSelector`: must match `[a-zA-Z0-9_][a-zA-Z0-9_./:#$-]{0,511}` and cannot contain `..`. Leading `-` is rejected.

Red reproduction accepts exit code **`1`** and **`101`** (for Rust `cargo test`). The output must also contain the agent's expected failure substring, match the failure pattern (`failed`, `failure`, `failures`, `AssertionError`, `*Exception`, `FAIL`, `not ok`), and not match invalid patterns (compilation error, missing symbol, no tests found, etc.).

### Optional `commands.setup`

- `npm ci` / `npm ci --offline`
- `pnpm install --offline`
- `yarn install --offline`
- `bundle install --local`
- `dotnet restore`
- `cargo fetch --offline`
- `python -m pip install --no-index -r requirements.txt`
- `pip install --no-index -r requirements.txt`

### Optional `commands.build`

- `./gradlew classes` / `./gradlew build -x test` / `gradle classes`
- `mvn compile` / `mvn -o compile` / `./mvnw compile`
- `npm run build` / `pnpm build` / `yarn build`
- `go build ./...`
- `cargo build --offline`
- `dotnet build`
- `swift build`
- `make` / `make tests`
- `sbt compile`

---

## Services (`SandboxCatalog`)

Sidecar services run on the same isolated internal bridge network as the runner and are reachable by their declared alias (for example `postgres:5432`). RedGreen waits up to **90 seconds** for each service health probe and TCP port check before running tests.

| Alias | Pinned Image | Port | Memory | Required Env | Allowed Env Keys |
|---|---|---|---|---|---|
| `postgres:16` | `postgres@sha256:a0aa83bb...` | `5432` | 512 MiB | `POSTGRES_PASSWORD` | `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` |
| `mysql:8.4` | `mysql@sha256:40cbe63f...` | `3306` | 1024 MiB | `MYSQL_ROOT_PASSWORD` | `MYSQL_DATABASE`, `MYSQL_USER`, `MYSQL_PASSWORD`, `MYSQL_ROOT_PASSWORD` |
| `mongo:8` | `mongo@sha256:34be06c7...` | `27017` | 768 MiB | *(none)* | `MONGO_INITDB_DATABASE`, `MONGO_INITDB_ROOT_USERNAME`, `MONGO_INITDB_ROOT_PASSWORD` |
| `redis:7` | `redis@sha256:7f7d30b7...` | `6379` | 256 MiB | *(none)* | *(none)* |
| `mailpit` | `axllent/mailpit@sha256:1f1a1099...` | `1025` | 256 MiB | *(none)* | *(none)* |
| `minio` | `bitnamilegacy/minio@sha256:6dabb4a2...` | `9000` | 512 MiB | `MINIO_ROOT_USER`, `MINIO_ROOT_PASSWORD` | `MINIO_ROOT_USER`, `MINIO_ROOT_PASSWORD` |

Service alias names must match `[a-z][a-z0-9-]{0,61}[a-z0-9]|[a-z]` and cannot be `localhost`.

---

## `generators` & `env`

Variables whose names end in `PASSWORD`, `PASSWD`, `SECRET`, `TOKEN`, `PRIVATE_KEY`, `API_KEY`, or `SECRET_KEY` **must** reference a generator (never a literal secret):

```yaml
generators:
  db_password:
    type: random      # alphanumeric
    length: 32        # 16..1024
  jwt_secret:
    type: base64
    bytes: 32         # 16..1024

services:
  postgres:
    image: postgres:16
    env:
      POSTGRES_DB: app_test
      POSTGRES_USER: app
      POSTGRES_PASSWORD: "${{ generators.db_password }}"

env:
  DB_URL: jdbc:postgresql://postgres:5432/app_test
  DB_USER: app
  DB_PASSWORD: "${{ generators.db_password }}"
  JWT_SECRET: "${{ generators.jwt_secret }}"
```

Reserved runner env keys are blocked (`PATH`, `HOME`, `SHELL`, `ENV`, `BASH*`, `LD_*`, `DOCKER_*`, `REDGREEN_*`, `GITHUB_*`, `GIT_*`, `JAVA_*`, `GRADLE_*`, `MAVEN_*`, `NODE_*`, `NPM_*`, `PYTHON*`, `PIP_*`, `RUBY*`, `PERL*`, `DOTNET_*`, `RUST*`, `CARGO_*`, `GOFLAGS`, `GOTOOLCHAIN`, `GOPATH`, `GOROOT`, `GOENV`, `HTTP_PROXY`, `HTTPS_PROXY`, `ALL_PROXY`, `NO_PROXY`, etc.).

---

## Complete Language Examples

### Rust (with vendored offline crates)

The `rust:1` image has no pre-cached crates and runs offline. Vendor dependencies into the repo with:

```bash
cargo vendor
```

Add `.cargo/config.toml`:

```toml
[source.crates-io]
replace-with = "vendored-sources"

[source.vendored-sources]
directory = "vendor"
```

Then add `red-green.agent.yml`:

```yaml
version: 1
runtime:
  image: rust:1
workspace:
  source_root: src
  test_root: tests
commands:
  test: cargo test --offline
  test_single: cargo test --offline {test}
instructions: |
  Dependencies are vendored in ./vendor with .cargo/config.toml.
  Write integration tests under tests/ as standalone .rs files.
```

> Make sure `vendor/` stays under the 30,000-file / 256 MiB snapshot cap.

### Node.js (built-in test runner)

```yaml
version: 1
runtime:
  image: node:22
workspace:
  source_root: src
  test_root: tests
commands:
  test: node --test
  test_single: node --test {test}
```

### Java / Spring Boot (Gradle + Postgres)

```yaml
version: 1
runtime:
  image: java:25
workspace:
  source_root: src/main/java
  test_root: src/test/java
generators:
  pg_pass:
    type: random
    length: 32
services:
  postgres:
    image: postgres:16
    env:
      POSTGRES_DB: app_test
      POSTGRES_USER: postgres
      POSTGRES_PASSWORD: "${{ generators.pg_pass }}"
env:
  SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/app_test
  SPRING_DATASOURCE_USERNAME: postgres
  SPRING_DATASOURCE_PASSWORD: "${{ generators.pg_pass }}"
commands:
  test: ./gradlew test
  test_single: ./gradlew test --tests {test}
```

### Python (`pytest`)

```yaml
version: 1
runtime:
  image: python:3.13
workspace:
  source_root: src
  test_root: tests
commands:
  test: python3 -m pytest
  test_single: python3 -m pytest {test}
```

---

## Preloading a Runtime Image on the Worker

On the EC2 worker host, `docker save | wd load` with the containerd snapshotter imports images as `moby-dangling@sha256:...`. Tag the exact digest reference in `rgworker`'s containerd `moby` namespace so `--pull=never` can find it:

```bash
uid=$(id -u rgworker)
wd() { sudo -u rgworker -H docker --host "unix:///run/user/$uid/docker.sock" "$@"; }

img="rust@sha256:2c873f08f668851095c2df73442a1a3097ba696d5a3ad46b05b52b69cf6b2e19"
digest="${img#*@}"

sudo docker pull "$img"
sudo docker save "$img" | wd load
sudo -u rgworker -H ctr -a "/run/user/$uid/docker/containerd/containerd.sock" -n moby \
  images tag "moby-dangling@$digest" "docker.io/library/$img"

wd image inspect "$img" --format '{{json .RepoDigests}}'
```

*(For non-Docker-Hub-library images such as `oven/bun@...`, `denoland/deno@...`, `axllent/mailpit@...`, or `mcr.microsoft.com/...`, use `docker.io/$img` or `$img` as appropriate instead of `docker.io/library/$img`.)*
