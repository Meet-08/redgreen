package com.meet.redgreen.features.sandbox;

import com.meet.redgreen.error.AppException;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.UUID;

// Only the backend can publish here. Neither the worker account nor a staged job can grant permission.
record RunApproval(Path directory, Path state, UUID run, UUID incident) {
    void claim(UUID project) {
        Path grant = directory.resolve(run.toString());
        try {
            if (!Files.isRegularFile(grant, LinkOption.NOFOLLOW_LINKS) || Files.size(grant) > 256) throw denied();
            var lines = Files.readAllLines(grant);
            if (lines.size() != 4 || !run.toString().equals(lines.get(0))
                    || !incident.toString().equals(lines.get(1)) || !project.toString().equals(lines.get(2))) {
                throw denied();
            }
            long approved = Long.parseLong(lines.get(3));
            long now = Instant.now().getEpochSecond();
            if (approved > now || approved <= now - 3600) throw denied();
            Files.createDirectory(state.resolve(run.toString()));
        } catch (IOException | NumberFormatException e) {
            throw denied();
        }
    }

    private static AppException.Forbidden denied() {
        return new AppException.Forbidden("A fresh human approval is required for this fix run");
    }
}
