package com.curiosity.agent_backend.repository;

import com.curiosity.agent_backend.domain.Channel;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ChannelRepository extends JpaRepository<Channel, Long> {
    Optional<Channel> findBySlug(String slug);
    List<Channel> findAllByOrderByNameAsc();
}
