package com.meet.redgreen.features.auth;

import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends ListCrudRepository<User, UUID> {

    Optional<User> findByGithubUserId(long githubUserId);

    @Query("""
            INSERT INTO users (github_user_id, github_login, display_name, email, avatar_url, last_login_at)
            VALUES (:githubUserId, :githubLogin, :displayName, :email, :avatarUrl, :loginAt)
            ON CONFLICT (github_user_id) DO UPDATE SET
                github_login = EXCLUDED.github_login,
                display_name = EXCLUDED.display_name,
                email = EXCLUDED.email,
                avatar_url = EXCLUDED.avatar_url,
                last_login_at = EXCLUDED.last_login_at
            RETURNING id, github_user_id, github_login, display_name, email, avatar_url,
                      last_login_at, created_at, updated_at
            """)
    User upsertByGitHubUserId(
            @Param("githubUserId") long githubUserId,
            @Param("githubLogin") String githubLogin,
            @Param("displayName") String displayName,
            @Param("email") String email,
            @Param("avatarUrl") String avatarUrl,
            @Param("loginAt") Instant loginAt
    );
}
