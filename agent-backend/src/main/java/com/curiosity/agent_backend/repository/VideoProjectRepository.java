package com.curiosity.agent_backend.repository;

import com.curiosity.agent_backend.domain.VideoProject;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface VideoProjectRepository extends JpaRepository<VideoProject, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from VideoProject p where p.id = :id")
    Optional<VideoProject> lockById(Long id);

    // Covers even the first claim on an unused name, across application instances.
    @Query(value = "select 1 from pg_advisory_xact_lock(hashtextextended(:folder, 0))", nativeQuery = true)
    int lockFolder(String folder);

    boolean existsByFolderNameIgnoreCase(String folder);
    boolean existsByFolderNameIgnoreCaseAndIdNot(String folder, Long id);

    List<VideoProject> findAllByOrderByCreatedAtDesc();

    // Uzun videodan türetilen Short'lar
    List<VideoProject> findBySourceProjectIdOrderByCreatedAtAsc(Long sourceProjectId);
}
