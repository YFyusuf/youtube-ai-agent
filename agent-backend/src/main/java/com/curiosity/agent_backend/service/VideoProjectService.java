package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.PipelineStep;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

@Service
public class VideoProjectService {

    private final VideoProjectRepository projectRepository;

    public VideoProjectService(VideoProjectRepository projectRepository) {
        this.projectRepository = projectRepository;
    }

    @Transactional
    public VideoProject createProject(String topic, String folderName) {
        VideoProject project = new VideoProject();
        project.setTopic(topic);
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

    private void setFolder(VideoProject project, String raw) {
        String folder = sanitizeFolderName(raw);
        projectRepository.lockFolder(folder);
        boolean taken = project.getId() == null
                ? projectRepository.existsByFolderNameIgnoreCase(folder)
                : projectRepository.existsByFolderNameIgnoreCaseAndIdNot(folder, project.getId());
        if (taken) throw new PipelineConflict("Bu klasör adı başka bir projeye ait.");
        project.setFolderName(folder);
    }

    // Klasör adını dosya sistemine güvenli hale getirir:
    // küçük harf, harf/rakam dışı her şey tire, path kaçışı yok
    private String sanitizeFolderName(String raw) {
        if (raw == null) throw new PipelineInputException("Klasör adı boş olamaz.");
        String cleaned = raw.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9çğıöşü]+", "-")
                .replaceAll("^-+|-+$", "");
        if (cleaned.isBlank()) {
            throw new PipelineInputException("Geçerli bir klasör adı üretilemedi.");
        }
        if (cleaned.matches("con|prn|aux|nul|com[1-9]|lpt[1-9]"))
            throw new PipelineInputException("Bu klasör adı sistem tarafından kullanılıyor.");
        return cleaned.length() > 60 ? cleaned.substring(0, 60) : cleaned;
    }
}
