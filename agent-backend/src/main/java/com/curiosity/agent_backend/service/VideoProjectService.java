package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.Channel;
import com.curiosity.agent_backend.domain.PipelineStep;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.ChannelRepository;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class VideoProjectService {

    private final VideoProjectRepository projectRepository;
    private final ChannelRepository channelRepository;
    private final String defaultChannel;

    public VideoProjectService(VideoProjectRepository projectRepository,
                               ChannelRepository channelRepository,
                               @Value("${content.default-channel}") String defaultChannel) {
        this.projectRepository = projectRepository;
        this.channelRepository = channelRepository;
        this.defaultChannel = defaultChannel;
    }

    // channelId/format boşsa varsayılan kanal ve uzun video kullanılır
    @Transactional
    public VideoProject createProject(String topic, String folderName, Long channelId, VideoFormat format) {
        VideoProject project = new VideoProject();
        project.setTopic(topic);
        project.setChannel(channelId == null ? defaultChannel() : channelRepository.findById(channelId)
                .orElseThrow(() -> new PipelineInputException("Kanal bulunamadı: " + channelId)));
        project.setFormat(format == null ? VideoFormat.LONG : format);
        setFolder(project, folderName == null || folderName.isBlank() ? topic : folderName);

        int index = 0;
        for (StepType type : StepType.values()) {
            PipelineStep step = new PipelineStep();
            step.setType(type);
            step.setOrderIndex(index++);
            project.addStep(step);
        }

        return projectRepository.save(project);
    }

    @Transactional
    public VideoProject updateFolderName(Long id, String folderName) {
        VideoProject project = projectRepository.lockById(id)
                .orElseThrow(() -> new PipelineInputException("Proje bulunamadı."));
        PipelineState.requireIdle(project);
        setFolder(project, folderName);
        return projectRepository.save(project);
    }

    @Transactional(readOnly = true)
    public List<VideoProject> getAllProjects() {
        return projectRepository.findAllByOrderByCreatedAtDesc();
    }

    @Transactional(readOnly = true)
    public VideoProject getProject(Long id) {
        return projectRepository.findById(id)
                .orElseThrow(() -> new PipelineInputException("Proje bulunamadı: " + id));
    }

    private Channel defaultChannel() {
        return channelRepository.findBySlug(defaultChannel)
                .orElseThrow(() -> new IllegalStateException("Varsayılan kanal yok: " + defaultChannel));
    }

    private void setFolder(VideoProject project, String raw) {
        String folder = Slugs.of(raw);
        projectRepository.lockFolder(folder);
        boolean taken = project.getId() == null
                ? projectRepository.existsByFolderNameIgnoreCase(folder)
                : projectRepository.existsByFolderNameIgnoreCaseAndIdNot(folder, project.getId());
        if (taken) throw new PipelineConflict("Bu klasör adı başka bir projeye ait.");
        project.setFolderName(folder);
    }
}
