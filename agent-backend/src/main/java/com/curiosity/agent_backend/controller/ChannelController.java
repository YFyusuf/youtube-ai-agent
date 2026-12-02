package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.dto.ChannelRequest;
import com.curiosity.agent_backend.dto.ChannelResponse;
import com.curiosity.agent_backend.service.ChannelService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/channels")
public class ChannelController {

    private final ChannelService channels;

    public ChannelController(ChannelService channels) {
        this.channels = channels;
    }

    @GetMapping
    public List<ChannelResponse> getChannels() {
        return channels.list().stream().map(ChannelResponse::from).toList();
    }

    @PostMapping
    public ChannelResponse create(@RequestBody ChannelRequest request) {
        return ChannelResponse.from(channels.create(request.name(), request.voiceFile(), request.voiceEngine(),
                request.contentType(), request.profile()));
    }

    @PutMapping("/{id}")
    public ChannelResponse update(@PathVariable Long id, @RequestBody ChannelRequest request) {
        return ChannelResponse.from(channels.update(id, request.name(), request.voiceFile(), request.voiceEngine(),
                request.contentType(), request.profile()));
    }
}
