package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import org.springframework.stereotype.Component;

import java.util.Locale;

/** ARCHIVE adımı: yayınlanan projeyi Drive'a taşı, SSD'yi boşalt (bkz. ArchiveService). */
@Component
class ArchiveHandler implements PipelineStepHandler {
    private final ArchiveService archive;

    ArchiveHandler(ArchiveService archive) {
        this.archive = archive;
    }

    @Override
    public StepType supportedType() {
        return StepType.ARCHIVE;
    }

    @Override
    public Result execute(VideoProject project, RunOptions options) {
        var report = archive.archive(project);
        if (report.files() == 0)
            return Result.done("Proje zaten arşivde: " + report.archiveDir());
        String log = "Arşivlendi: " + report.files() + " dosya (" + mb(report.bytes()) + "), SHA-256 ile doğrulandı.\n"
                + "SSD'de açılan yer: " + mb(report.freedBytes()) + " (kurgu ara dosyaları dahil).\n"
                + "Arşiv: " + report.archiveDir();
        if (report.notDeleted() > 0)
            log += "\nNot: " + report.notDeleted() + " yerel dosya silinemedi (açık olabilir); arşiv sağlam, elle silebilirsin.";
        return Result.done(log);
    }

    private static String mb(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0);
    }
}
