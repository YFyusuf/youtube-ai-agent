package com.curiosity.agent_backend.dto;

/** Kanal ekleme/düzenleme; düzenlemede null bırakılan alan (ve profil) değişmez.
 *  voiceEngine: "QWEN" | "XTTS"; contentType: "DOCUMENTARY" | "SERIES" (eklemede boşsa varsayılan). */
public record ChannelRequest(String name, String voiceFile, String voiceEngine, String contentType,
                             ChannelProfileDto profile) {}
