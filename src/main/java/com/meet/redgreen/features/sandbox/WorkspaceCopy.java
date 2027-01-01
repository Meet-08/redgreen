package com.meet.redgreen.features.sandbox;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;

// Only copy regular files from a trusted, stationary checkout. Never bind a host path.
final class WorkspaceCopy extends SimpleFileVisitor<Path> implements AutoCloseable {
    private final Path root;
    final Path directory;

    WorkspaceCopy(Path root) throws IOException {
        this.root = root.toRealPath();
        directory = Files.createTempDirectory("rg-work-");
    }

    void prepare() throws IOException {
        if (directory.startsWith(root)) throw DockerCli.failure("workspace location");
        Files.walkFileTree(root, this);
    }

    private boolean excluded(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.equals(".git") || name.equals(".docker-data") || name.equals(".env")
                || name.startsWith(".env.") || name.endsWith(".pem") || name.equals("red-green.agent.yml");
    }

    @Override
    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
        if (!dir.equals(root)) {
            if (excluded(dir)) return FileVisitResult.SKIP_SUBTREE;
            Files.createDirectory(directory.resolve(root.relativize(dir)));
        }
        return FileVisitResult.CONTINUE;
    }

    @Override
    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
        if (!excluded(file)) {
            if (!attrs.isRegularFile()) throw DockerCli.failure("unsupported workspace file");
            Files.copy(file, directory.resolve(root.relativize(file)), LinkOption.NOFOLLOW_LINKS);
        }
        return FileVisitResult.CONTINUE;
    }

    @Override
    public void close() throws IOException {
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
