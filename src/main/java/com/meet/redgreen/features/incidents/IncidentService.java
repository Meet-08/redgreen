package com.meet.redgreen.features.incidents;

import com.meet.redgreen.error.AppException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class IncidentService {
    private final IncidentJdbcRepository incidents;

    @Transactional
    public void deleteIncident(String rawId, UUID userId) {
        UUID id;
        try {
            id = UUID.fromString(rawId);
        } catch (IllegalArgumentException ex) {
            throw new AppException.NotFound("Incident");
        }
        if (!id.toString().equalsIgnoreCase(rawId) || !incidents.lockForDeletion(id, userId)) {
            throw new AppException.NotFound("Incident");
        }
        if (incidents.deleteWithoutActiveRun(id, userId) == 0) {
            throw new AppException.Conflict("Wait for the active fix run to finish before deleting this incident.");
        }
    }
}
