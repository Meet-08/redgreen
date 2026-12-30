package com.meet.redgreen.features.projects;

import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.features.projects.ProjectDtos.CreateProjectRequest;
import com.meet.redgreen.features.projects.ProjectDtos.ProjectCreatedResponse;
import com.meet.redgreen.features.projects.ProjectDtos.ProjectSummary;
import com.meet.redgreen.features.projects.ProjectDtos.RotateKeyResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/projects")
@RequiredArgsConstructor
public class ProjectController {

    private final ProjectService projectService;

    @PostMapping
    public ResponseEntity<ProjectCreatedResponse> createProject(
            @AuthenticationPrincipal SessionPrincipal principal,
            @RequestBody CreateProjectRequest request
    ) {
        ProjectCreatedResponse created = projectService.createProject(principal, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping
    public List<ProjectSummary> listProjects(@AuthenticationPrincipal SessionPrincipal principal) {
        return projectService.listProjects(principal);
    }

    @PostMapping("/{id}/rotate-key")
    public RotateKeyResponse rotateApiKey(
            @AuthenticationPrincipal SessionPrincipal principal,
            @PathVariable("id") String projectId
    ) {
        return projectService.rotateApiKey(principal, projectId);
    }

    @PostMapping("/{id}/deactivate")
    public ProjectSummary deactivateProject(
            @AuthenticationPrincipal SessionPrincipal principal,
            @PathVariable("id") String projectId
    ) {
        return projectService.deactivateProject(principal, projectId);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteProject(
            @AuthenticationPrincipal SessionPrincipal principal,
            @PathVariable("id") String projectId
    ) {
        projectService.deleteProject(principal, projectId);
        return ResponseEntity.noContent().build();
    }
}
