package com.meet.redgreen.features.sandbox;

import com.meet.redgreen.error.AppException;

import java.util.List;
import java.util.Map;
import java.util.Set;

record SandboxCatalog(String image, int port, int memoryMb, Set<String> required,
                      List<String> command, List<String> probe) {
    private static final Map<String, SandboxCatalog> SERVICES = Map.of(
            "postgres:16", new SandboxCatalog(
                    "postgres@sha256:a0aa83bb6b608d6d3471e79745b6be0fd25f09d1ae6a2ad87bb4b0074816ffbf",
                    5432, 512, Set.of("POSTGRES_PASSWORD"), List.of(),
                    List.of("pg_isready", "-h", "127.0.0.1")),
            "mysql:8.4", new SandboxCatalog(
                    "mysql@sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea",
                    3306, 1024, Set.of("MYSQL_ROOT_PASSWORD"), List.of(),
                    List.of("mysqladmin", "ping", "-h", "127.0.0.1")),
            "mongo:8", new SandboxCatalog(
                    "mongo@sha256:34be06c7f5c32c92e765027e9a06b6dd7765906e724a809e3e988155695bf236",
                    27017, 768, Set.of(), List.of(),
                    List.of("mongosh", "--quiet", "--eval", "db.adminCommand({ping:1})")),
            "redis:7", new SandboxCatalog(
                    "redis@sha256:7f7d30b7fdd09467bac58198a1f166dd69789d348d4fe859cccb20e0cf287fbe",
                    6379, 256, Set.of(), List.of(), List.of("redis-cli", "ping")),
            "mailpit", new SandboxCatalog(
                    "axllent/mailpit@sha256:1f1a10999bb1ff72519f4d2693b1e08d878dd90f3beeb6abb5ecf1889f960721",
                    1025, 256, Set.of(), List.of(), List.of("/mailpit", "readyz")),
            "minio", new SandboxCatalog(
                    "bitnamilegacy/minio@sha256:6dabb4a2088c9a79908de3bc05f4586c23ad2182c8908e7e3acbf61c1467fb20",
                    9000, 512, Set.of("MINIO_ROOT_USER", "MINIO_ROOT_PASSWORD"),
                    List.of("minio", "server", "/bitnami/minio/data"),
                    List.of("curl", "-fsS", "http://127.0.0.1:9000/minio/health/ready"))
    );

    static SandboxCatalog service(String alias) {
        var spec = SERVICES.get(alias);
        if (spec == null) throw new AppException.BadRequest("Unsupported service image");
        return spec;
    }
}
