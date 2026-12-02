package com.curiosity.agent_backend.repository;

import com.curiosity.agent_backend.domain.Series;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SeriesRepository extends JpaRepository<Series, Long> {
    List<Series> findAllByOrderByNameAsc();
    List<Series> findByChannelIdOrderByNameAsc(Long channelId);
}
