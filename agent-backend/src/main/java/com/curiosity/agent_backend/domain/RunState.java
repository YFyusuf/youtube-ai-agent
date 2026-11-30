package com.curiosity.agent_backend.domain;

/** Projenin pipeline'ı şu an ne durumda (adım durumlarından ayrı, "motor" durumu). */
public enum RunState {
    IDLE,                   // çalışmıyor
    ACTIVE,                 // kuyrukta ya da bir adım çalışıyor
    AWAITING_APPROVAL,      // hibrit mod: adım bitti, devam için onay bekliyor
    AWAITING_PAID_APPROVAL  // abonelikler tükendi: ücretli API onayı bekliyor
}
