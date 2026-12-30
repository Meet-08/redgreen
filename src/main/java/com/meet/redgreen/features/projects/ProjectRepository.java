package com.meet.redgreen.features.projects;

import org.springframework.data.repository.ListCrudRepository;

import java.util.UUID;

public interface ProjectRepository extends ListCrudRepository<ProjectEntity, UUID> {

    boolean existsByGithubRepoId(long githubRepoId);
}
