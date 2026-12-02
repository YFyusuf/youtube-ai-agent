package com.curiosity.agent_backend.repository;

import com.curiosity.agent_backend.domain.SeriesCharacter;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SeriesCharacterRepository extends JpaRepository<SeriesCharacter, Long> {
    List<SeriesCharacter> findBySeriesIdOrderByOrderIndexAscIdAsc(Long seriesId);
    boolean existsBySeriesIdAndTag(Long seriesId, String tag);
    void deleteBySeriesId(Long seriesId);
}
