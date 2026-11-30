package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.*;

public interface PipelineStepHandler {
    StepType supportedType();
    Result execute(VideoProject project, RunOptions options);

    /** Tek bir adım çalıştırmasına özel seçenekler. */
    record RunOptions(boolean allowPaidApi) {
        // Varsayılan: ücretli API kullanılmaz
        public static final RunOptions DEFAULT = new RunOptions(false);
    }

    /** paidApprovalNeeded: adım, ücretli API onayı olmadığı için durdu. */
    record Result(StepStatus status, String log, boolean paidApprovalNeeded) {
        static Result done(String log) { return new Result(StepStatus.DONE, log, false); }
        static Result failed(String log) { return new Result(StepStatus.FAILED, log, false); }
        static Result paidApprovalNeeded(String log) { return new Result(StepStatus.FAILED, log, true); }
        static Result waiting(String log) { return new Result(StepStatus.WAITING, log, false); }
    }
}
