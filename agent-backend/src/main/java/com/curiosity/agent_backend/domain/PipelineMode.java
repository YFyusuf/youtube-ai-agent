package com.curiosity.agent_backend.domain;

/** HYBRID: her adımdan sonra kullanıcı onayı bekler. AUTO: onay beklemeden sonraki adıma geçer. */
public enum PipelineMode {
    HYBRID,
    AUTO
}
