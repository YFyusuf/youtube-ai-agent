package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.RunState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.concurrent.Executor;

import static com.curiosity.agent_backend.service.PipelineStepHandler.RunOptions;

/**
 * Pipeline motoru: adımları sırayla arka planda çalıştırır.
 * HYBRID modda her adımdan sonra durup onay bekler, AUTO modda devam eder.
 * İşler tek iş parçacıklı kuyruktan geçer (GPU/XTTS aynı anda tek iş).
 */
@Service
public class PipelineRunner {
    private static final Logger log = LoggerFactory.getLogger(PipelineRunner.class);
    private final PipelineState state;
    private final PipelineService pipeline;
    private final Executor executor;

    public PipelineRunner(PipelineState state, PipelineService pipeline,
                          @Qualifier("pipelineExecutor") Executor executor) {
        this.state = state;
        this.pipeline = pipeline;
        this.executor = executor;
    }

    /** Başlat ya da hata sonrası yeniden dene. */
    public void start(Long projectId) {
        state.beginRun(projectId, EnumSet.of(RunState.IDLE));
        submit(projectId, RunOptions.DEFAULT);
    }

    /** Hibrit mod: kullanıcı adımın çıktısını onayladı, sıradakine geç. */
    public void approve(Long projectId) {
        state.beginRun(projectId, EnumSet.of(RunState.AWAITING_APPROVAL));
        submit(projectId, RunOptions.DEFAULT);
    }

    /** Kullanıcı ücretli API'ye onay verdi: SADECE bekleyen adım bir kez API'ye izinli koşar. */
    public void approvePaid(Long projectId) {
        state.beginRun(projectId, EnumSet.of(RunState.AWAITING_PAID_APPROVAL));
        submit(projectId, new RunOptions(true));
    }

    public void stop(Long projectId) {
        state.requestStop(projectId);
    }

    private void submit(Long projectId, RunOptions firstStep) {
        try {
            executor.execute(() -> run(projectId, firstStep));
        } catch (RuntimeException ex) {
            state.abortRun(projectId);
            throw ex;
        }
    }

    void run(Long projectId, RunOptions firstStep) {
        var options = firstStep;
        try {
            Long stepId;
            while ((stepId = state.nextStep(projectId)) != null) {
                var finished = pipeline.runStep(stepId, options, true);
                options = RunOptions.DEFAULT; // ücretli onay tek adımlık
                if (!state.afterStep(projectId, finished.getStatus())) return;
            }
        } catch (PipelineConflict ex) {
            // Kullanıcı arada durdurdu ya da adımın ön koşulu bozuldu
            log.info("Pipeline durdu project={} reason={}", projectId, ex.getMessage());
            state.abortRun(projectId);
        } catch (RuntimeException ex) {
            log.error("Pipeline runner failed project={} exception={}", projectId, ex.getClass().getName());
            state.abortRun(projectId);
        }
    }
}
