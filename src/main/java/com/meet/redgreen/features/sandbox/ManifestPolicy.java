package com.meet.redgreen.features.sandbox;

import com.meet.redgreen.error.AppException;

import java.util.*;
import java.util.regex.Pattern;

final class ManifestPolicy {
    private ManifestPolicy() {}

    // Complete argv templates. Approving a runner does not approve arbitrary flags or subcommands.
    private static final Map<String, String> TESTS = Map.ofEntries(
            Map.entry("./gradlew test", "--tests {test}"),
            Map.entry("gradle test", "--tests {test}"),
            Map.entry("mvn test", "-Dtest={test}"),
            Map.entry("mvn -o test", "-Dtest={test}"),
            Map.entry("./mvnw test", "-Dtest={test}"),
            Map.entry("sbt test", "testOnly {test}"),
            Map.entry("pytest", "{test}"),
            Map.entry("python -m pytest", "{test}"),
            Map.entry("python3 -m pytest", "{test}"),
            Map.entry("python -m unittest", "{test}"),
            Map.entry("python3 -m unittest", "{test}"),
            Map.entry("node --test", "{test}"),
            Map.entry("npm test", "-- {test}"),
            Map.entry("npm run test", "-- {test}"),
            Map.entry("pnpm test", "{test}"),
            Map.entry("yarn test", "{test}"),
            Map.entry("bun test", "{test}"),
            Map.entry("deno test", "{test}"),
            Map.entry("go test ./...", "-run {test}"),
            Map.entry("cargo test", "{test}"),
            Map.entry("cargo test --offline", "{test}"),
            Map.entry("dotnet test", "--filter {test}"),
            Map.entry("bundle exec rspec", "{test}"),
            Map.entry("vendor/bin/phpunit", "--filter {test}"),
            Map.entry("./vendor/bin/phpunit", "--filter {test}"),
            Map.entry("./tests", "--gtest_filter={test}"),
            Map.entry("swift test", "--filter {test}"),
            Map.entry("mix test", "{test}"),
            Map.entry("dart test", "{test}"),
            Map.entry("prove -r t", "{test}"),
            Map.entry("Rscript tests/all.R", "{test}"),
            Map.entry("cabal test", "{test}")
    );
    private static final Set<String> SETUP = Set.of("npm ci", "npm ci --offline", "pnpm install --offline",
            "yarn install --offline", "bundle install --local", "dotnet restore", "cargo fetch --offline",
            "python -m pip install --no-index -r requirements.txt", "pip install --no-index -r requirements.txt");
    private static final Set<String> BUILD = Set.of("./gradlew classes", "./gradlew build -x test",
            "gradle classes", "mvn compile", "mvn -o compile", "./mvnw compile", "npm run build",
            "pnpm build", "yarn build", "go build ./...", "cargo build --offline", "dotnet build",
            "swift build", "make", "make tests", "sbt compile");

    private static final Map<String, Set<String>> SERVICE_KEYS = Map.of(
            "postgres:16", Set.of("POSTGRES_DB", "POSTGRES_USER", "POSTGRES_PASSWORD"),
            "mysql:8.4", Set.of("MYSQL_DATABASE", "MYSQL_USER", "MYSQL_PASSWORD", "MYSQL_ROOT_PASSWORD"),
            "mongo:8", Set.of("MONGO_INITDB_DATABASE", "MONGO_INITDB_ROOT_USERNAME", "MONGO_INITDB_ROOT_PASSWORD"),
            "minio", Set.of("MINIO_ROOT_USER", "MINIO_ROOT_PASSWORD"),
            "mailpit", Set.of(), "redis:7", Set.of());
    private static final Pattern RESERVED = Pattern.compile(
            "PATH|HOME|SHELL|ENV|BASH.*|IFS|CDPATH|GLOBIGNORE|SHELLOPTS|TMPDIR|HOSTNAME|USER|LOGNAME|"
            + "LD_.*|DYLD_.*|DOCKER_.*|CONTAINER_.*|KUBECONFIG|REDGREEN_.*|GITHUB_.*|GIT_.*|"
            + "JAVA_.*|_JAVA_OPTIONS|JDK_.*|GRADLE_.*|MAVEN_.*|NODE_.*|NPM_.*|PYTHON.*|PIP_.*|"
            + "RUBY.*|PERL.*|GCONV_PATH|GLIBC_.*|DOTNET_.*|COMPlus_.*|RUST.*|CARGO_.*|"
            + "GOFLAGS|GOTOOLCHAIN|GOPATH|GOROOT|GOENV|HTTP_PROXY|HTTPS_PROXY|ALL_PROXY|NO_PROXY",
            Pattern.CASE_INSENSITIVE);

    static Map<String, List<String>> commands(Map<String, String> raw) {
        String suite = raw.get("test");
        require(suite != null && TESTS.containsKey(suite));
        var commands = new HashMap<String, List<String>>();
        commands.put("test", List.of(suite.split(" ")));
        String single = raw.getOrDefault("test_single", "").replace("\"{test}\"", "{test}").replace("'{test}'", "{test}");
        String expected = switch (suite) {
            case "sbt test" -> "sbt testOnly {test}";
            case "prove -r t" -> "prove {test}";
            case "Rscript tests/all.R" -> "Rscript {test}";
            default -> suite + " " + TESTS.get(suite);
        };
        boolean maven = suite.startsWith("mvn ") || suite.startsWith("./mvnw ");
        require(single.equals(expected) || (maven && single.equals(suite.replace(" test", " -Dtest={test} test"))));
        commands.put("test_single", suite.equals("sbt test") ? List.of("sbt", "testOnly {test}") : List.of(single.split(" ")));
        for (String step : List.of("setup", "build")) {
            if (raw.containsKey(step)) {
                String command = raw.get(step);
                require((step.equals("setup") ? SETUP : BUILD).contains(command));
                commands.put(step, List.of(command.split(" ")));
            }
        }
        return Map.copyOf(commands);
    }

    static void environment(String service, String key, String template) {
        if (service == null) {
            require(!RESERVED.matcher(key).matches());
        } else {
            require(SERVICE_KEYS.getOrDefault(service, Set.of()).contains(key));
        }
        if (key.toUpperCase(Locale.ROOT).matches(".*(PASSWORD|PASSWD|SECRET|TOKEN|PRIVATE_KEY|API_KEY|SECRET_KEY)$")) {
            require(template.matches("\\$\\{\\{ *generators\\.[A-Za-z0-9_]+ *}}"));
        }
    }

    static void require(boolean condition) {
        if (!condition) throw new AppException.BadRequest("Manifest violates sandbox policy");
    }
}
