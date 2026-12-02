package com.curiosity.agent_backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

// Testler gerçek çalışma alanına (C:/CuriosityStudio) ve Drive arşivine asla dosya yazmasın
@SpringBootTest(properties = {"content.base-dir=${java.io.tmpdir}/curiosity-studio-test",
        "content.archive-dir=${java.io.tmpdir}/curiosity-archive-test"})
@EnabledIfEnvironmentVariable(named = "PIPELINE_TEST_POSTGRES", matches = "true")
class SettingsIntegrationTest {
    @Autowired VoiceService voices;
    @Autowired ChannelService channels;
    @Autowired WorkspaceService workspace;
    @Autowired OutputPaths paths;

    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    @Test void uploadsValidWavWithSafeUniqueNameAndRejectsBadOnes() throws Exception {
        var first = voices.upload(wav(8), "Benim Sesim.wav", "Anlatıcı " + tag, 1000);
        assertEquals("anlatici-" + tag + ".wav", first.file());
        assertEquals(8.0, first.durationSeconds(), 0.01);
        // Aynı ad: eskisi korunur, yenisi -2 olur
        var second = voices.upload(wav(10), "x.wav", "anlatici-" + tag, 1000);
        assertEquals("anlatici-" + tag + "-2.wav", second.file());
        assertTrue(voices.list().stream().anyMatch(v -> v.file().equals(first.file()) && v.durationSeconds() == 8.0));

        assertThrows(PipelineInputException.class, () -> voices.upload(wav(3), "kisa.wav", "kisa-" + tag, 1000));
        assertThrows(PipelineInputException.class, () -> voices.upload(wav(61), "uzun.wav", "uzun-" + tag, 1000));
        assertThrows(PipelineInputException.class, () -> voices.upload(
                new ByteArrayInputStream("bu ses değil".getBytes(StandardCharsets.UTF_8)), "sahte.wav", "sahte-" + tag, 10));
        assertThrows(PipelineInputException.class, () -> voices.upload(wav(8), "ses.mp3", "mp3-" + tag, 1000));
        assertThrows(PipelineInputException.class, () -> voices.upload(wav(8), "ses.wav", null, VoiceService.MAX_BYTES + 1));
        // Reddedilen yüklemeler klasörde iz bırakmaz
        var dir = Path.of(paths.voicesDir());
        try (var files = Files.list(dir)) {
            assertTrue(files.map(p -> p.getFileName().toString())
                    .noneMatch(n -> n.endsWith(".tmp") || n.contains("kisa-" + tag) || n.contains("sahte-" + tag)));
        }

        // Yol kaçışı ve isim kuralı dışı istekler dosya vermez
        assertTrue(voices.path("../secrets.wav").isEmpty());
        assertTrue(voices.path("..\\..\\x.wav").isEmpty());
        assertTrue(voices.path("Buyuk.wav").isEmpty());
        assertTrue(voices.path(first.file()).isPresent());
    }

    @Test void createsAndUpdatesChannelsWithFixedSlugAndExistingVoice() throws Exception {
        var voice = voices.upload(wav(8), "v.wav", "kanal-sesi-" + tag, 1000).file();

        var channel = channels.create("Gece Masalları " + tag, voice, null);
        assertEquals("gece-masallari-" + tag, channel.getSlug());
        assertEquals(voice, channel.getVoiceFile());
        assertThrows(PipelineConflict.class, () -> channels.create("gece masalları " + tag, voice, null));
        assertThrows(PipelineInputException.class, () -> channels.create("Başka " + tag, "yok-" + tag + ".wav", null));
        assertThrows(PipelineInputException.class, () -> channels.create("  ", voice, null));

        var other = voices.upload(wav(9), "v.wav", "kanal-sesi-" + tag, 1000).file();
        var updated = channels.update(channel.getId(), "Yeni Ad " + tag, other, null);
        assertEquals("Yeni Ad " + tag, updated.getName());
        assertEquals(other, updated.getVoiceFile());
        assertEquals("gece-masallari-" + tag, updated.getSlug(), "slug değişmez");
        assertThrows(PipelineInputException.class, () -> channels.update(channel.getId(), null, "../x.wav", null));

        // Profil: boş metin "varsayılanı kullan" (null) olarak saklanır; profil verilmezse değişmez
        var profiled = channels.update(channel.getId(), null, null, new com.curiosity.agent_backend.dto.ChannelProfileDto(
                "kids science", "  ", null, null, "pastel 3D", null, false, "FAST"));
        assertEquals("kids science", profiled.getDescription());
        assertNull(profiled.getTone());
        assertEquals("pastel 3D", profiled.getVisualStyle());
        assertEquals(Boolean.FALSE, profiled.getQuestionEnding());
        assertEquals("pastel 3D", channels.update(channel.getId(), "Yeni Ad " + tag, null, null).getVisualStyle());

        // İçerik türü: seçilmediyse belgesel; dizi seçilebilir, bilinmeyen tür reddedilir
        assertEquals(com.curiosity.agent_backend.domain.ContentType.DOCUMENTARY, channel.effectiveContentType());
        var series = channels.update(channel.getId(), null, null, null, "series", null);
        assertEquals(com.curiosity.agent_backend.domain.ContentType.SERIES, series.getContentType());
        assertEquals("SERIES", com.curiosity.agent_backend.dto.ChannelResponse.from(series).contentType());
        assertThrows(PipelineInputException.class, () -> channels.update(channel.getId(), null, null, null, "vlog", null));
        var seriesChannel = channels.create("Dizi " + tag, voice, null, "SERIES", null);
        assertEquals(com.curiosity.agent_backend.domain.ContentType.SERIES, seriesChannel.getContentType());

        // Özet: kanalın outro durumu ve çalışma alanı yolları
        var brand = Files.createDirectories(Path.of(paths.brandDir(updated)));
        Files.write(brand.resolve("outro.png"), new byte[]{1});
        Files.write(brand.resolve("outro-voice-01.wav"), new byte[]{1});
        var summary = workspace.summary();
        assertEquals(paths.baseDir(), summary.baseDir());
        var outro = summary.outros().stream().filter(o -> o.channelSlug().equals(updated.getSlug())).findFirst().orElseThrow();
        assertTrue(outro.image());
        assertEquals(1, outro.voices());
        assertTrue(summary.voices() >= 2);
    }

    // Belirtilen sürede 16 kHz mono sessiz PCM WAV
    private static ByteArrayInputStream wav(int seconds) throws Exception {
        var format = new AudioFormat(16000, 16, 1, true, false);
        byte[] pcm = new byte[16000 * 2 * seconds];
        var out = new ByteArrayOutputStream();
        AudioSystem.write(new AudioInputStream(new ByteArrayInputStream(pcm), format, 16000L * seconds),
                AudioFileFormat.Type.WAVE, out);
        return new ByteArrayInputStream(out.toByteArray());
    }
}
