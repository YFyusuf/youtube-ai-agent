package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.Channel;
import com.curiosity.agent_backend.domain.ContentType;
import com.curiosity.agent_backend.domain.VoiceEngine;
import com.curiosity.agent_backend.dto.ChannelProfileDto;
import com.curiosity.agent_backend.repository.ChannelRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Kanallar: listele, ekle, adını/sesini değiştir. Slug (klasör adı) eklerken
 * addan üretilir ve bir daha değişmez; yoksa mevcut proje ve arşiv yolları kopar.
 */
@Service
public class ChannelService {
    private final ChannelRepository channels;
    private final VoiceService voices;

    public ChannelService(ChannelRepository channels, VoiceService voices) {
        this.channels = channels;
        this.voices = voices;
    }

    @Transactional(readOnly = true)
    public List<Channel> list() {
        return channels.findAllByOrderByNameAsc();
    }

    // İçeriden çağrıda @Transactional devreye girmez: kısa imzalar da kendi transaction'ını açar
    @Transactional
    public Channel create(String name, String voiceFile, ChannelProfileDto profile) {
        return create(name, voiceFile, null, null, profile);
    }

    @Transactional
    public Channel create(String name, String voiceFile, String voiceEngine, String contentType,
                          ChannelProfileDto profile) {
        var channel = new Channel();
        channel.setName(requireName(name));
        channel.setSlug(Slugs.of(name));
        if (channels.findBySlug(channel.getSlug()).isPresent())
            throw new PipelineConflict("Bu adla bir kanal zaten var: " + channel.getSlug());
        channel.setVoiceFile(requireVoice(voiceFile));
        channel.setVoiceEngine(parseEngine(voiceEngine));
        channel.setContentType(parseContentType(contentType));
        if (profile != null) applyProfile(channel, profile);
        return channels.save(channel);
    }

    @Transactional
    public Channel update(Long id, String name, String voiceFile, ChannelProfileDto profile) {
        return update(id, name, voiceFile, null, null, profile);
    }

    // Motor değişikliği sadece yeni seslendirmelere uygulanır (mevcut sesler silinmez).
    // Tür değişikliği mevcut projelere dokunmaz; yeni üretimler yeni türe göre yapılır.
    @Transactional
    public Channel update(Long id, String name, String voiceFile, String voiceEngine, String contentType,
                          ChannelProfileDto profile) {
        var channel = channels.findById(id)
                .orElseThrow(() -> new PipelineInputException("Kanal bulunamadı: " + id));
        if (name != null) channel.setName(requireName(name));
        if (voiceFile != null) channel.setVoiceFile(requireVoice(voiceFile));
        if (voiceEngine != null && !voiceEngine.isBlank()) channel.setVoiceEngine(parseEngine(voiceEngine));
        if (contentType != null && !contentType.isBlank()) channel.setContentType(parseContentType(contentType));
        if (profile != null) applyProfile(channel, profile);
        return channel;
    }

    private static ContentType parseContentType(String value) {
        try {
            return ContentType.parse(value);
        } catch (IllegalArgumentException ex) {
            throw new PipelineInputException("İçerik türü DOCUMENTARY ya da SERIES olmalı.");
        }
    }

    private static VoiceEngine parseEngine(String value) {
        try {
            return VoiceEngine.parse(value);
        } catch (IllegalArgumentException ex) {
            throw new PipelineInputException("Ses motoru QWEN ya da XTTS olmalı.");
        }
    }

    // Profilin tamamı birlikte kaydedilir; boş metin "varsayılanı kullan" demek (null)
    private static void applyProfile(Channel channel, ChannelProfileDto profile) {
        channel.setDescription(blankToNull(profile.description()));
        channel.setTone(blankToNull(profile.tone()));
        channel.setReview(blankToNull(profile.review()));
        channel.setVisualRules(blankToNull(profile.visualRules()));
        channel.setVisualStyle(blankToNull(profile.visualStyle()));
        channel.setThumbnailStyle(blankToNull(profile.thumbnailStyle()));
        channel.setQuestionEnding(profile.questionEnding());
        var style = blankToNull(profile.editStyle());
        if (style != null && !style.equals("DOCUMENTARY") && !style.equals("FAST"))
            throw new PipelineInputException("Kurgu stili DOCUMENTARY ya da FAST olmalı.");
        channel.setEditStyle(style);
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) return null;
        if (value.length() > 8000) throw new PipelineInputException("Profil alanları en fazla 8000 karakter olabilir.");
        return value.strip();
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank()) throw new PipelineInputException("Kanal adı boş olamaz.");
        if (name.trim().length() > 80) throw new PipelineInputException("Kanal adı en fazla 80 karakter olabilir.");
        return name.trim();
    }

    // Seslendirme kanalın sesini kullanır; olmayan dosya VOICE adımında patlardı
    private String requireVoice(String voiceFile) {
        if (!voices.exists(voiceFile))
            throw new PipelineInputException("Ses dosyası bulunamadı: " + voiceFile);
        return voiceFile;
    }
}
