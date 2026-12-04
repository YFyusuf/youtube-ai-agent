package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentException;
import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.Channel;
import com.curiosity.agent_backend.domain.ContentType;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.repository.ChannelRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

// Ayrı/atılabilir PostgreSQL ile çalışır (bkz. PipelineIntegrationTest)
// Testler gerçek çalışma alanına (C:/CuriosityStudio) ve Drive arşivine asla dosya yazmasın
@SpringBootTest(properties = {"content.base-dir=${java.io.tmpdir}/curiosity-studio-test",
        "content.archive-dir=${java.io.tmpdir}/curiosity-archive-test"})
@EnabledIfEnvironmentVariable(named = "PIPELINE_TEST_POSTGRES", matches = "true")
class SeriesIntegrationTest {
    @Autowired SeriesService series;
    @Autowired VideoProjectService projects;
    @Autowired ChannelRepository channels;
    @MockitoBean AgentGateway agent;

    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    private Channel channel(String name, ContentType type) {
        var c = new Channel();
        c.setSlug(Slugs.of(name));
        c.setName(name);
        c.setVoiceFile("curiosity-narrator.wav");
        c.setContentType(type);
        return channels.save(c);
    }

    @Test void seriesOnlyOnSeriesChannelsAndCharactersGetStableUniqueTags() {
        var documentary = channel("Belgesel " + tag, ContentType.DOCUMENTARY);
        assertThrows(PipelineInputException.class,
                () -> series.create(documentary.getId(), new SeriesService.SeriesInput("X", null)));

        var dizi = channel("Dizi " + tag, ContentType.SERIES);
        var created = series.create(dizi.getId(), new SeriesService.SeriesInput(" The Hollow ", "A town that forgets."));
        assertEquals("The Hollow", created.getName());
        assertEquals(List.of(created.getId()), series.list(dizi.getId()).stream().map(s -> s.getId()).toList());

        var mira = series.addCharacter(created.getId(),
                new SeriesService.CharacterInput("Mira Vale", "pale, red scarf", "quiet, sharp", "young woman, soft"));
        assertEquals("MIRA_VALE", mira.getTag());
        assertThrows(PipelineConflict.class, () -> series.addCharacter(created.getId(),
                new SeriesService.CharacterInput("mira vale", null, null, null)));
        assertThrows(PipelineInputException.class, () -> series.addCharacter(created.getId(),
                new SeriesService.CharacterInput(" ", null, null, null)));

        // Ad değişir, etiket değişmez (eski repliklerin karakteri kopmasın); boş metin = null
        var renamed = series.updateCharacter(mira.getId(),
                new SeriesService.CharacterInput("Mira", "pale", " ", "young woman"));
        assertEquals("Mira", renamed.getName());
        assertEquals("MIRA_VALE", renamed.getTag());
        assertNull(renamed.getPersonality());

        var tom = series.addCharacter(created.getId(), new SeriesService.CharacterInput("Tom", null, null, null));
        assertEquals(List.of("MIRA_VALE", "TOM"),
                series.charactersOf(created.getId()).stream().map(c -> c.getTag()).toList());
        series.deleteCharacter(tom.getId());
        assertEquals(1, series.charactersOf(created.getId()).size());
    }

    @Autowired CharacterCardService cards;

    @Test void characterImageCandidatesAreKeptAndOneIsApproved() throws Exception {
        var dizi = channel("Dizi Kart " + tag, ContentType.SERIES);
        var s = series.create(dizi.getId(), new SeriesService.SeriesInput("Cards " + tag, null));
        var bare = series.addCharacter(s.getId(), new SeriesService.CharacterInput("Bare", null, null, null));
        assertThrows(PipelineInputException.class, () -> cards.generateImage(bare.getId()));   // görünüş yok

        var mira = series.addCharacter(s.getId(), new SeriesService.CharacterInput("Mira", "pale, red scarf", null, null));
        var bytes = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.when(agent.characterImage(org.mockito.ArgumentMatchers.eq("Mira"),
                org.mockito.ArgumentMatchers.eq("pale, red scarf"), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            var file = java.nio.file.Path.of(call.<String>getArgument(2));
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.write(file, new byte[]{(byte) bytes.incrementAndGet()});
            return new AgentGateway.Media(file.toString());
        });
        var before = cards.imageCandidates(mira.getId()).size();   // eski koşulardan kalan olabilir
        var first = cards.generateImage(mira.getId());
        var both = cards.generateImage(mira.getId());
        assertEquals(before + 1, first.size());
        assertEquals(before + 2, both.size());
        assertTrue(both.getFirst().matches("candidate-\\d{14}(-\\d+)?\\.jpg"), both.getFirst());
        assertTrue(cards.imageCandidate(mira.getId(), "../../secrets.jpg").isEmpty());   // yol kaçışı yok

        var approved = cards.approveImage(mira.getId(), both.getLast());
        assertNotNull(approved.getImageFile());
        assertTrue(approved.getImageFile().endsWith("/MIRA/image.jpg"), approved.getImageFile());
        assertArrayEquals(java.nio.file.Files.readAllBytes(cards.imageCandidate(mira.getId(), both.getLast()).orElseThrow()),
                java.nio.file.Files.readAllBytes(cards.approvedImage(mira.getId()).orElseThrow()));
        assertTrue(com.curiosity.agent_backend.dto.SeriesResponse.Character.from(approved).hasImage());
        assertThrows(PipelineInputException.class, () -> cards.approveImage(mira.getId(), "candidate-x.jpg"));
    }

    @Test void characterVoiceComesFromTheDescriptionAndIsApprovedSeparately() throws Exception {
        var dizi = channel("Dizi Ses " + tag, ContentType.SERIES);
        var s = series.create(dizi.getId(), new SeriesService.SeriesInput("Voices " + tag, null));
        var silent = series.addCharacter(s.getId(), new SeriesService.CharacterInput("Silent", "a man", null, null));
        assertThrows(PipelineInputException.class, () -> cards.generateVoice(silent.getId()));   // ses tarifi yok

        var elias = series.addCharacter(s.getId(), new SeriesService.CharacterInput("Elias", null, null, "old, raspy"));
        org.mockito.Mockito.when(agent.characterVoice(org.mockito.ArgumentMatchers.eq("old, raspy"),
                org.mockito.ArgumentMatchers.anyString())).thenAnswer(call -> {
            var file = java.nio.file.Path.of(call.<String>getArgument(1));
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.write(file, new byte[]{7});
            return new AgentGateway.Media(file.toString());
        });
        // Test DB her koşuda sıfırlanır ama geçici klasör kalır: aynı dizi id'sinde eski adaylar olabilir
        var before = cards.candidates(elias.getId(), CharacterCardService.Kind.VOICE).size();
        var imagesBefore = cards.imageCandidates(elias.getId()).size();
        var voices = cards.generateVoice(elias.getId());
        assertEquals(before + 1, voices.size());
        assertTrue(voices.getFirst().matches("voice-candidate-\\d{14}(-\\d+)?\\.wav"), voices.getFirst());
        // Ses ve görsel adayları birbirine karışmaz; görsel kalıbıyla ses dosyası onaylanamaz
        assertEquals(imagesBefore, cards.imageCandidates(elias.getId()).size());
        assertThrows(PipelineInputException.class, () -> cards.approveImage(elias.getId(), voices.getFirst()));

        var approved = cards.approve(elias.getId(), CharacterCardService.Kind.VOICE, voices.getFirst());
        assertTrue(approved.getVoiceFile().endsWith("/ELIAS/voice.wav"), approved.getVoiceFile());
        assertNull(approved.getImageFile());
        assertTrue(com.curiosity.agent_backend.dto.SeriesResponse.Character.from(approved).hasVoice());
        assertTrue(cards.approved(elias.getId(), CharacterCardService.Kind.VOICE).isPresent());
    }

    @Autowired PipelineService pipeline;

    @Test void episodeScriptIsWrittenWithTheSeriesWorldAndCharacters() {
        var dizi = channel("Dizi Senaryo " + tag, ContentType.SERIES);
        // Konuşma ağırlıklı dizi (%65) ve dikey bölüm: ikisi de yazara gider
        assertThrows(PipelineInputException.class, () -> series.create(dizi.getId(),
                new SeriesService.SeriesInput("Too Chatty " + tag, null, 95)));
        var s = series.create(dizi.getId(), new SeriesService.SeriesInput("Lighthouse " + tag, "An island that forgets.", 65));
        series.addCharacter(s.getId(), new SeriesService.CharacterInput("Elias", null, "old, curt", null));
        series.addCharacter(s.getId(), new SeriesService.CharacterInput("Mira Vale", null, null, null));
        series.createEpisode(s.getId(), "Pilot " + tag, null, null, VideoFormat.LONG);
        var second = series.createEpisode(s.getId(), "The Light " + tag, null, null, VideoFormat.SHORT);

        var expected = new AgentGateway.SeriesInfo("Lighthouse " + tag, "An island that forgets.", 2, List.of(
                new AgentGateway.SeriesCharacterInfo("ELIAS", "Elias", "old, curt"),
                new AgentGateway.SeriesCharacterInfo("MIRA_VALE", "Mira Vale", null)), 65);
        var script = "Narration. [ELIAS]: \"Go home.\" Who lit it?";
        org.mockito.Mockito.when(agent.generateEpisodeScript(org.mockito.ArgumentMatchers.eq("The Light " + tag),
                org.mockito.ArgumentMatchers.eq("SHORT"), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(expected), org.mockito.ArgumentMatchers.eq(false)))
                .thenReturn(new AgentGateway.Script("The Light " + tag, script, true, 1, List.of(), null, null, null));
        org.mockito.Mockito.when(agent.reviewEpisodeScript(org.mockito.ArgumentMatchers.eq("The Light " + tag),
                org.mockito.ArgumentMatchers.eq(script), org.mockito.ArgumentMatchers.eq("SHORT"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(expected),
                org.mockito.ArgumentMatchers.eq(false)))
                .thenReturn(new AgentGateway.Review(true, "OK", List.of(), List.of(), null));

        var stepId = second.getSteps().stream().filter(st -> st.getType() == com.curiosity.agent_backend.domain.StepType.SCRIPT)
                .findFirst().orElseThrow().getId();
        var step = pipeline.runStep(stepId);
        assertEquals(com.curiosity.agent_backend.domain.StepStatus.DONE, step.getStatus(), step.getLog());
        assertTrue(step.getLog().contains("2. bölüm, 2 karakter"), step.getLog());
        // Dizi bölümünde normal senaryo yolu kullanılmaz
        org.mockito.Mockito.verify(agent, org.mockito.Mockito.never()).generateScript(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Autowired PipelineState state;
    @Autowired com.curiosity.agent_backend.repository.SeriesCharacterRepository characterRepository;

    @Test void episodeVoiceUsesEachCharactersApprovedVoiceAndStopsWhenOneIsMissing() {
        var dizi = channel("Dizi Cok Ses " + tag, ContentType.SERIES);
        var s = series.create(dizi.getId(), new SeriesService.SeriesInput("Voices Ep " + tag, null));
        var elias = series.addCharacter(s.getId(), new SeriesService.CharacterInput("Elias", null, null, null));
        series.addCharacter(s.getId(), new SeriesService.CharacterInput("Mira", null, null, null));   // konuşmuyor
        var episode = series.createEpisode(s.getId(), "Voices " + tag, null, null, VideoFormat.LONG);
        var text = "Dark night. [ELIAS]: \"Go home.\" Who lit it?";
        state.saveScript(stepId(episode, com.curiosity.agent_backend.domain.StepType.SCRIPT), text);
        org.mockito.Mockito.when(agent.splitScript(text, "LONG")).thenReturn(new AgentGateway.Split(List.of(text), 1, "auto"));
        pipeline.runStep(stepId(episode, com.curiosity.agent_backend.domain.StepType.SPLIT));
        org.mockito.Mockito.when(agent.planCues(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(new AgentGateway.CuePlan(List.of(List.of()), 1.6, null));
        var voiceStep = stepId(episode, com.curiosity.agent_backend.domain.StepType.VOICE);

        // Elias'ın onaylı sesi yok: seslendirme hiç başlamaz
        var failed = pipeline.runStep(voiceStep);
        assertEquals(com.curiosity.agent_backend.domain.StepStatus.FAILED, failed.getStatus());
        assertTrue(failed.getLog().contains("Elias [ELIAS]"), failed.getLog());
        org.mockito.Mockito.verify(agent, org.mockito.Mockito.never()).speakAs(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyDouble());

        // Ses onaylandı: anlatıcı kanal sesiyle, replik Elias'ın sesiyle (sadece konuşan karakter gider)
        var approved = characterRepository.findById(elias.getId()).orElseThrow();
        approved.setVoiceFile("C:/x/ELIAS/voice.wav");
        characterRepository.save(approved);
        org.mockito.Mockito.when(agent.speakAs(org.mockito.ArgumentMatchers.eq(text), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq("QWEN"), org.mockito.ArgumentMatchers.eq(java.util.Map.of("ELIAS", "C:/x/ELIAS/voice.wav")),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(1), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq(List.of()), org.mockito.ArgumentMatchers.anyDouble()))
                .thenReturn(new AgentGateway.Speech("ep.wav", List.of()));
        var done = pipeline.runStep(voiceStep);
        assertEquals(com.curiosity.agent_backend.domain.StepStatus.DONE, done.getStatus(), done.getLog());
        assertTrue(done.getLog().contains("Karakter sesleri: ELIAS"), done.getLog());
        org.mockito.Mockito.verify(agent, org.mockito.Mockito.never()).generateTts(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any());
    }

    @Test void characterScenesUseTheApprovedCardAndStopWhenItIsMissing() {
        var dizi = channel("Dizi Sahne " + tag, ContentType.SERIES);
        var s = series.create(dizi.getId(), new SeriesService.SeriesInput("Scenes " + tag, null));
        var elias = series.addCharacter(s.getId(), new SeriesService.CharacterInput("Elias", "old man", null, null));
        var episode = series.createEpisode(s.getId(), "Scenes " + tag, null, null, VideoFormat.LONG);
        var text = "Dark night. The lamp was cold.";
        state.saveScript(stepId(episode, com.curiosity.agent_backend.domain.StepType.SCRIPT), text);
        org.mockito.Mockito.when(agent.splitScript(text, "LONG")).thenReturn(new AgentGateway.Split(List.of(text), 1, "auto"));
        pipeline.runStep(stepId(episode, com.curiosity.agent_backend.domain.StepType.SPLIT));

        // Dizi bölümü sahne planından geçer: her sahne kendi metniyle (replik sahnesi tırnaklı)
        var cast = List.of(new AgentGateway.SeriesCharacterInfo("ELIAS", "Elias", null));
        var plan = List.of(List.of(
                new AgentGateway.Beat("\"Dark night.\"", "ai", "[ELIAS] climbs the stairs", null, "speech"),
                new AgentGateway.Beat("The lamp was cold.", "ai", "A cold lamp on wet stone", null)));
        org.mockito.Mockito.when(agent.planScenes(org.mockito.ArgumentMatchers.eq("Scenes " + tag),
                org.mockito.ArgumentMatchers.eq(List.of(text)), org.mockito.ArgumentMatchers.eq("LONG"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(cast),
                org.mockito.ArgumentMatchers.eq(false)))
                .thenReturn(new AgentGateway.BeatPlan(plan, null));
        var promptStep = pipeline.runStep(stepId(episode, com.curiosity.agent_backend.domain.StepType.VISUAL_PROMPTS));
        assertTrue(promptStep.getLog().contains("Sahne planı: 2 sahne (1 konuşma"), promptStep.getLog());
        org.mockito.Mockito.verify(agent, org.mockito.Mockito.never()).generateImagePrompts(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyBoolean());

        // Elias'ın onaylı görseli yok: hiçbir görsel üretilmez
        var imagesStep = stepId(episode, com.curiosity.agent_backend.domain.StepType.IMAGES);
        var failed = pipeline.runStep(imagesStep);
        assertEquals(com.curiosity.agent_backend.domain.StepStatus.FAILED, failed.getStatus());
        assertTrue(failed.getLog().contains("onaylı görseli yok: Elias [ELIAS]"), failed.getLog());

        var approved = characterRepository.findById(elias.getId()).orElseThrow();
        approved.setImageFile("C:/x/ELIAS/image.jpg");
        characterRepository.save(approved);
        org.mockito.Mockito.when(agent.generateSceneImage(org.mockito.ArgumentMatchers.eq("[ELIAS] climbs the stairs"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(1), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("LONG"), org.mockito.ArgumentMatchers.eq(1), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(List.of(new AgentGateway.CharacterReference("ELIAS", "Elias", "C:/x/ELIAS/image.jpg")))))
                .thenReturn(new AgentGateway.Media("scene.jpg"));
        org.mockito.Mockito.when(agent.generateImage(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("LONG"),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any())).thenReturn(new AgentGateway.Media("plain.jpg"));
        var done = pipeline.runStep(imagesStep);
        assertEquals(com.curiosity.agent_backend.domain.StepStatus.DONE, done.getStatus(), done.getLog());
        // Karakterli sahne Seedream yolundan (1 kez), karaktersiz sahne Flux yolundan
        org.mockito.Mockito.verify(agent, org.mockito.Mockito.times(1)).generateImage(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any());
    }

    @Autowired MediaService media;
    @Autowired com.curiosity.agent_backend.repository.PipelineStepRepository stepRepository;
    @Autowired ScriptPartService partService;
    @Autowired OutputPaths outputPaths;
    @Autowired com.curiosity.agent_backend.repository.PartImageRepository imageRepository;

    @Test void imagesStepMakesSpeechClipsFromCardsAndAmbientClipsFromStillsAndRejectionsDoNotFailIt() throws Exception {
        var dizi = channel("Dizi Klip " + tag, ContentType.SERIES);
        var s = series.create(dizi.getId(), new SeriesService.SeriesInput("Clips " + tag, null));
        var elias = series.addCharacter(s.getId(), new SeriesService.CharacterInput("Elias", "old man", null, null));
        var card = characterRepository.findById(elias.getId()).orElseThrow();
        card.setImageFile("C:/x/ELIAS/image.jpg");
        characterRepository.save(card);
        // Dinleyen: kadrajda (omuz üstü) ama konuşmaz
        var mira = series.addCharacter(s.getId(), new SeriesService.CharacterInput("Mira", "young woman", null, null));
        var miraCard = characterRepository.findById(mira.getId()).orElseThrow();
        miraCard.setImageFile("C:/x/MIRA/image.jpg");
        characterRepository.save(miraCard);
        var episode = series.createEpisode(s.getId(), "Clips " + tag, null, null, VideoFormat.SHORT);
        var text = "Rain on the glass. [ELIAS]: \"Stay.\"";
        state.saveScript(stepId(episode, com.curiosity.agent_backend.domain.StepType.SCRIPT), text);
        org.mockito.Mockito.when(agent.splitScript(text, "SHORT")).thenReturn(new AgentGateway.Split(List.of(text), 1, "auto"));
        pipeline.runStep(stepId(episode, com.curiosity.agent_backend.domain.StepType.SPLIT));
        org.mockito.Mockito.when(agent.planScenes(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new AgentGateway.BeatPlan(List.of(List.of(
                        new AgentGateway.Beat("Rain on the glass.", "ai", "rain on a dark window", null, "ambient"),
                        new AgentGateway.Beat("\"Stay.\"", "ai", "over the shoulder of [MIRA], facing [ELIAS] by the door",
                                null, "speech", "ELIAS"))), null));
        var prompts = pipeline.runStep(stepId(episode, com.curiosity.agent_backend.domain.StepType.VISUAL_PROMPTS));
        assertTrue(prompts.getLog().contains("1 konuşma: karakter kartlarıyla video, 1 hareketli ortam"), prompts.getLog());

        // Görseller çalışma alanında gerçek dosya
        var dir = java.nio.file.Path.of(outputPaths.directory(episode, OutputPaths.IMAGES));
        java.nio.file.Files.createDirectories(dir);
        var still = dir.resolve("part-01-01.jpg");
        var speechStill = dir.resolve("part-01-02.jpg");
        java.nio.file.Files.write(still, new byte[]{1});
        java.nio.file.Files.write(speechStill, new byte[]{1});
        org.mockito.Mockito.when(agent.generateImage(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new AgentGateway.Media(still.toString().replace('\\', '/')));
        org.mockito.Mockito.when(agent.generateSceneImage(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new AgentGateway.Media(speechStill.toString().replace('\\', '/')));
        // Ortam klibi olur; konuşma klibi Veo filtresine takılır
        var refs = List.of(new AgentGateway.CharacterReference("ELIAS", "Elias", "C:/x/ELIAS/image.jpg"),
                new AgentGateway.CharacterReference("MIRA", "Mira", "C:/x/MIRA/image.jpg"));
        org.mockito.Mockito.when(agent.sceneVideo(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> {
                    if (!((List<?>) inv.getArgument(7)).isEmpty())
                        throw new AgentException.Rejected("Klip üretilemedi: güvenlik filtresi", null);
                    return new AgentGateway.SceneVideo(inv.getArgument(2), inv.getArgument(3), 4, 0.12);
                });
        var imagesStep = stepId(episode, com.curiosity.agent_backend.domain.StepType.IMAGES);
        var done = pipeline.runStep(imagesStep);
        assertEquals(com.curiosity.agent_backend.domain.StepStatus.DONE, done.getStatus(), done.getLog());
        assertTrue(done.getLog().contains("Sahne klipleri: 1 yeni (~$0.12"), done.getLog());
        assertTrue(done.getLog().contains("bölüm 1 sahne 2: Klip üretilemedi: güvenlik filtresi"), done.getLog());
        org.mockito.Mockito.verify(agent).sceneVideo(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq("over the shoulder of [MIRA], facing [ELIAS] by the door"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq("LITE"), org.mockito.ArgumentMatchers.eq("SHORT"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                // İkisinin kartı referans, ama SADECE konuşan konuşur (Mira'nın ağzı oynamasın)
                org.mockito.ArgumentMatchers.eq(refs), org.mockito.ArgumentMatchers.eq(List.of("ELIAS")));

        var list = partService.imagesByPart(partService.getParts(episode.getId())).values().iterator().next();
        var ambient = list.getFirst();
        var speech = list.get(1);
        assertEquals("AMBIENT", ambient.getMotion());
        assertEquals("SPEECH", speech.getMotion());
        assertTrue(ambient.getVideoFile().matches(".*/part-01-01-veo-\\d+\\.mp4"), ambient.getVideoFile());
        assertNull(speech.getVideoFile());
        assertTrue(PartResponseCheck.hasVideo(imageRepository.findById(ambient.getId()).orElseThrow()));

        // Elle tekrar: yine reddedilirse Görseller adımı bozulmaz
        assertThrows(AgentException.class, () -> media.generateSceneVideo(speech.getId(), "LITE"));
        assertEquals(com.curiosity.agent_backend.domain.StepStatus.DONE,
                stepRepository.findById(imagesStep).orElseThrow().getStatus());
        // Bu sefer geçer: karakterli klip Fast
        org.mockito.Mockito.reset(agent);
        org.mockito.Mockito.when(agent.sceneVideo(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> new AgentGateway.SceneVideo(inv.getArgument(2), "FAST", 8, 0.64));
        assertEquals("FAST", media.generateSceneVideo(speech.getId(), "LITE").getVideoModel());

        // Görsel değişince klip düşer (eski görseli gösterirdi)
        var changed = dir.resolve("part-01-01-new.jpg");
        java.nio.file.Files.write(changed, new byte[]{2});
        org.mockito.Mockito.when(agent.generateImage(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new AgentGateway.Media(changed.toString().replace('\\', '/')));
        var regenerated = media.regenerateImage(ambient.getId());
        assertNull(regenerated.getVideoFile());
        assertNull(regenerated.getVideoModel());
    }

    @Autowired ProjectDeletionService deletion;
    @Autowired com.curiosity.agent_backend.repository.VideoProjectRepository projectRepository;

    @Test void deletingAnEpisodeRemovesItsRecordAndLocalFolderAndFreesTheSeries() throws Exception {
        var dizi = channel("Dizi Sil " + tag, ContentType.SERIES);
        var s = series.create(dizi.getId(), new SeriesService.SeriesInput("Delete " + tag, null));
        var episode = series.createEpisode(s.getId(), "Delete " + tag, null, null, VideoFormat.SHORT);
        var text = "Rain on the glass.";
        state.saveScript(stepId(episode, com.curiosity.agent_backend.domain.StepType.SCRIPT), text);
        org.mockito.Mockito.when(agent.splitScript(text, "SHORT")).thenReturn(new AgentGateway.Split(List.of(text), 1, "auto"));
        pipeline.runStep(stepId(episode, com.curiosity.agent_backend.domain.StepType.SPLIT));
        var folder = java.nio.file.Path.of(outputPaths.projectDirectory(episode));
        java.nio.file.Files.createDirectories(folder.resolve("images"));
        java.nio.file.Files.write(folder.resolve("images/part-01-01.jpg"), new byte[]{1});

        // Çalışan adım varken silinmez
        var running = stepRepository.findById(stepId(episode, com.curiosity.agent_backend.domain.StepType.VOICE)).orElseThrow();
        running.setStatus(com.curiosity.agent_backend.domain.StepStatus.RUNNING);
        stepRepository.save(running);
        assertThrows(PipelineConflict.class, () -> deletion.delete(episode.getId()));
        running.setStatus(com.curiosity.agent_backend.domain.StepStatus.PENDING);
        stepRepository.save(running);

        // Bölümü olan dizi silinmez; bölüm silinince silinir
        assertThrows(PipelineConflict.class, () -> series.delete(s.getId()));
        var deleted = deletion.delete(episode.getId());
        assertEquals(folder.toAbsolutePath().normalize().toString().replace('\\', '/'), deleted);
        assertFalse(java.nio.file.Files.exists(folder));
        assertTrue(projectRepository.findById(episode.getId()).isEmpty());
        assertTrue(java.nio.file.Files.isDirectory(java.nio.file.Path.of(outputPaths.projectsRoot())));
        series.delete(s.getId());
    }

    private static final class PartResponseCheck {
        static boolean hasVideo(com.curiosity.agent_backend.domain.PartImage image) {
            return com.curiosity.agent_backend.dto.PartResponse.Image.from(image).hasVideo();
        }
    }

    private static Long stepId(com.curiosity.agent_backend.domain.VideoProject project,
                               com.curiosity.agent_backend.domain.StepType type) {
        return project.getSteps().stream().filter(st -> st.getType() == type).findFirst().orElseThrow().getId();
    }

    @Test void episodesAreNumberedInTheSeriesChannelAndBlockDeletion() {
        var dizi = channel("Dizi Bolum " + tag, ContentType.SERIES);
        var other = channel("Baska " + tag, ContentType.SERIES);
        var s = series.create(dizi.getId(), new SeriesService.SeriesInput("Night Shift " + tag, null));

        var first = series.createEpisode(s.getId(), "Pilot " + tag, null, null, VideoFormat.LONG);
        var second = series.createEpisode(s.getId(), "Second " + tag, null, dizi.getId(), VideoFormat.LONG);
        assertEquals(1, first.getEpisodeNumber());
        assertEquals(2, second.getEpisodeNumber());
        assertEquals(s.getId(), first.getSeriesId());
        assertEquals(dizi.getId(), first.getChannel().getId());
        assertEquals(2, series.episodeCount(s.getId()));
        // Dizi başka kanalın bölümü olarak açılamaz
        assertThrows(PipelineInputException.class,
                () -> series.createEpisode(s.getId(), "Wrong " + tag, null, other.getId(), VideoFormat.LONG));
        // Bölümü olan dizi silinmez; boş dizi silinir
        assertThrows(PipelineConflict.class, () -> series.delete(s.getId()));
        var empty = series.create(dizi.getId(), new SeriesService.SeriesInput("Empty " + tag, null));
        series.addCharacter(empty.getId(), new SeriesService.CharacterInput("Ghost", null, null, null));
        series.delete(empty.getId());
        assertThrows(PipelineInputException.class, () -> series.get(empty.getId()));
        // Dizisiz proje eskisi gibi
        assertNull(projects.createProject("Plain " + tag, null, null, null).getSeriesId());
    }
}
