package com.curiosity.agent_backend.dto;

/** Kanal ekleme/düzenleme; düzenlemede null bırakılan alan (ve profil) değişmez. */
public record ChannelRequest(String name, String voiceFile, ChannelProfileDto profile) {}
