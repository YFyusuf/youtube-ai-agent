package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class OutputPaths {
    private final String base;
    private final VideoProjectRepository projects;

    public OutputPaths(@Value("${content.base-dir}") String base,
                       VideoProjectRepository projects) {
        this.base = base.replace('\\', '/').replaceAll("/+$", "");
        this.projects = projects;
    }

    String directory(VideoProject project, String category) {
        var folder = project.getFolderName();
        if (folder == null || !folder.matches("[a-z0-9çğıöşü-]{1,60}"))
            throw new PipelineInputException("Geçerli bir proje klasörü belirleyin.");
        if (projects.existsByFolderNameIgnoreCaseAndIdNot(folder, project.getId()))
            throw new PipelineInputException("Klasör birden fazla projeye ait. Önce benzersiz bir ad belirleyin.");
        return base + "/" + folder + "/" + category;
    }
}
