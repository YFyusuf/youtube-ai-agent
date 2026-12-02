package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.dto.ProjectResponse;
import com.curiosity.agent_backend.service.ShortDerivationService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Uzun videodan Short türetme: fikir öner, seçileni Short projesi olarak aç, türetilenleri listele. */
@RestController
@RequestMapping("/api/projects/{id}/shorts")
public class ShortDerivationController {
    private final ShortDerivationService shorts;

    public ShortDerivationController(ShortDerivationService shorts) {
        this.shorts = shorts;
    }

    @GetMapping
    public List<ProjectResponse> derived(@PathVariable Long id) {
        return shorts.derivedShorts(id).stream().map(ProjectResponse::from).toList();
    }

    @GetMapping("/ideas")
    public List<ShortDerivationService.Idea> savedIdeas(@PathVariable Long id) {
        return shorts.savedIdeas(id);
    }

    // Önce sadece abonelikler; ücretli API gerekirse 402 döner, kullanıcı onaylarsa allowPaidApi=true
    @PostMapping("/ideas")
    public ShortDerivationService.Ideas generateIdeas(@PathVariable Long id,
                                                      @RequestParam(defaultValue = "false") boolean allowPaidApi) {
        return shorts.generateIdeas(id, allowPaidApi);
    }

    // channelId verilmezse Short kaynağın kanalında açılır
    @PostMapping
    public ProjectResponse create(@PathVariable Long id, @RequestBody ShortDerivationService.Idea idea,
                                  @RequestParam(required = false) Long channelId) {
        return ProjectResponse.from(shorts.createShort(id, idea, channelId));
    }
}
