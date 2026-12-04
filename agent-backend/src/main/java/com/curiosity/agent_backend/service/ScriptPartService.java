package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.*;
import com.curiosity.agent_backend.repository.PartImageRepository;
import com.curiosity.agent_backend.repository.ScriptPartRepository;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Bölümler (ScriptPart: metin + ses) ve görselleri (PartImage). Bölüm başına
 * IMAGES_PER_PART görsel; bölümün sesi boyunca sırayla ekrana gelirler.
 */
@Service
public class ScriptPartService {
    // Kullanıcının eski düzeni: ses dosyası başına birkaç görsel (~2 dk ses / 5 görsel ≈ 24 sn)
    public static final int IMAGES_PER_PART = 5;

    private final ScriptPartRepository parts;
    private final PartImageRepository images;
    private final PipelineState state;
    private final VideoProjectRepository projects;

    public ScriptPartService(ScriptPartRepository parts, PartImageRepository images, PipelineState state,
                             VideoProjectRepository projects) {
        this.parts = parts;
        this.images = images;
        this.state = state;
        this.projects = projects;
    }

    public List<ScriptPart> getParts(Long projectId) {
        return parts.findCurrentParts(projectId);
    }

    /** Bölümlerin görselleri, bölüm id'sine göre sıralı (görseli olmayan bölüm listede boş). */
    public Map<Long, List<PartImage>> imagesByPart(List<ScriptPart> current) {
        if (current.isEmpty()) return Map.of();
        var grouped = images.findForParts(current.stream().map(ScriptPart::getId).toList()).stream()
                .collect(Collectors.groupingBy(i -> i.getPart().getId(), LinkedHashMap::new, Collectors.toList()));
        var result = new LinkedHashMap<Long, List<PartImage>>();
        for (var part : current) result.put(part.getId(), grouped.getOrDefault(part.getId(), List.of()));
        return result;
    }

    public List<PartImage> imagesOf(Long partId) {
        return images.findForParts(List.of(partId));
    }

    static void validateText(String text) {
        if (text == null || text.isBlank()) throw new PipelineInputException("Part metni boş olamaz.");
        for (String sentence : text.trim().split("(?<=[.!?])\\s+")) {
            if (sentence.length() > 250) throw new PipelineInputException("Cümle uzunluğu 250 karakteri aşıyor.");
        }
    }

    /** Bölüm metni değişirse sesi ve (elle yazılmamış) görsel komutları geçersiz olur. */
    @Transactional
    public ScriptPart updatePart(Long id, String text) {
        var project = state.lockPartProject(id);
        var part = parts.findById(id).orElseThrow(() -> new PipelineInputException("Part bulunamadı."));
        validateText(text);
        if (Objects.equals(part.getText(), text.trim())) return part;
        part.setText(text.trim());
        part.setAudioFile(null);
        // Cümleler değişti: eski gerilim anları artık yanlış cümleyi gösterir; bu bölüm ansız kalır
        PartCues.set(part, java.util.List.of());
        PipelineState.invalidate(project, EnumSet.of(StepType.VOICE));
        // Metinden türetilmiş komutlar artık eski metni anlatıyor
        boolean discarded = false;
        for (var image : imagesOf(id)) {
            if (Boolean.TRUE.equals(image.getManualPrompt()) || image.getPrompt() == null) continue;
            image.setPrompt(null);
            image.setFile(null);
            discarded = true;
        }
        if (discarded) PipelineState.invalidate(project, EnumSet.of(StepType.VISUAL_PROMPTS, StepType.IMAGES));
        PipelineState.invalidateMediaDependents(project);
        return part;
    }

    /** Tek görselin komutunu elle değiştir; boş bırakılırsa VISUAL_PROMPTS yeniden yazar. */
    @Transactional
    public PartImage updateImagePrompt(Long imageId, String prompt) {
        var partId = images.partId(imageId).orElseThrow(() -> new PipelineInputException("Görsel bulunamadı."));
        var project = state.lockPartProject(partId);
        var image = images.findById(imageId).orElseThrow();
        String requested = prompt == null || prompt.isBlank() ? null : prompt.trim();
        if (Objects.equals(requested, image.getPrompt())) return image;
        image.setPrompt(requested);
        image.setManualPrompt(requested != null);
        image.setFile(null);
        var affected = EnumSet.of(StepType.IMAGES);
        if (requested == null) affected.add(StepType.VISUAL_PROMPTS);
        PipelineState.invalidate(project, affected);
        PipelineState.invalidateMediaDependents(project);
        return image;
    }

    @Transactional
    public void replaceParts(VideoProject project, List<String> texts) {
        if (texts == null || texts.isEmpty() || texts.stream().anyMatch(t -> t == null || t.isBlank()))
            throw new PipelineInputException("Agent geçerli part döndürmedi.");
        var managed = projects.getReferenceById(project.getId());
        images.deleteByProject(project.getId());
        parts.deleteAll(parts.findByProjectIdOrderByOrderIndexAsc(project.getId()));
        int index = 1;
        for (String text : texts) {
            var part = new ScriptPart();
            part.setProject(managed);
            part.setOrderIndex(index++);
            part.setText(text);
            parts.save(part);
        }
        managed.setCurrentSplit(true);
        PipelineState.invalidateAfterSplit(managed);
    }

    /** Hızlı kesim vuruş planı: bölümün görselleri vuruşlarla baştan kurulur (sıra = vuruş sırası). */
    @Transactional
    public void applyBeats(Long projectId, List<List<com.curiosity.agent_backend.agent.AgentGateway.Beat>> plan) {
        var current = getParts(projectId);
        if (plan == null || plan.size() != current.size() || plan.stream().anyMatch(g -> g == null || g.isEmpty()))
            throw new PipelineInputException("Agent her bölüm için vuruş planı döndürmedi.");
        var existing = imagesByPart(current);
        for (int i = 0; i < current.size(); i++) {
            var part = current.get(i);
            images.deleteAll(existing.get(part.getId()));
            images.flush();
            int slot = 1;
            for (var beat : plan.get(i)) {
                var image = new PartImage();
                image.setPart(part);
                image.setOrderIndex(slot++);
                image.setBeatText(beat.text());
                boolean stock = "stock".equals(beat.source());
                image.setSource(stock ? "STOCK" : "AI");
                image.setPrompt(stock ? null : beat.prompt());
                image.setQuery(stock ? beat.query() : null);
                image.setMotion(beat.motion() == null ? null : beat.motion().toUpperCase(java.util.Locale.ROOT));
                image.setSpeaker(beat.speaker());
                image.setManualPrompt(false);
                images.save(image);
            }
        }
        var project = current.getFirst().getProject();
        PipelineState.invalidate(project, EnumSet.of(StepType.IMAGES));
        PipelineState.invalidateMediaDependents(project);
    }

    /** Vuruşun görselini değiştir: tür (AI/STOCK), komut ya da arama sorgusu. Dosya yeniden üretilir. */
    @Transactional
    public PartImage updateBeatImage(Long imageId, String source, String prompt, String query) {
        var partId = images.partId(imageId).orElseThrow(() -> new PipelineInputException("Görsel bulunamadı."));
        var project = state.lockPartProject(partId);
        var image = images.findById(imageId).orElseThrow();
        String type = source == null ? (image.getSource() == null ? "AI" : image.getSource()) : source;
        if (!type.equals("AI") && !type.equals("STOCK"))
            throw new PipelineInputException("Görsel türü AI ya da STOCK olmalı (kendi görselin için yükle).");
        String p = prompt == null || prompt.isBlank() ? null : prompt.trim();
        String q = query == null || query.isBlank() ? null : query.trim();
        if (type.equals("AI") && p == null) throw new PipelineInputException("Yapay görsel için komut yaz.");
        if (type.equals("STOCK") && q == null) throw new PipelineInputException("Gerçek fotoğraf için arama sorgusu yaz.");
        image.setSource(type);
        image.setPrompt(type.equals("AI") ? p : null);
        image.setQuery(type.equals("STOCK") ? q : null);
        image.setManualPrompt(true);
        image.setFile(null);
        image.setStockId(null);
        image.setCredit(null);
        PipelineState.invalidate(project, EnumSet.of(StepType.IMAGES));
        PipelineState.invalidateMediaDependents(project);
        return image;
    }

    /** VISUAL_PROMPTS sonucu: bölüm başına IMAGES_PER_PART komut; elle yazılanlar korunur. */
    @Transactional
    public void applyPrompts(Long projectId, List<List<String>> prompts) {
        var current = getParts(projectId);
        if (prompts == null || prompts.size() != current.size() || prompts.stream().anyMatch(group ->
                group == null || group.size() != IMAGES_PER_PART || group.stream().anyMatch(p -> p == null || p.isBlank())))
            throw new PipelineInputException("Agent her bölüm için " + IMAGES_PER_PART + " geçerli görsel komutu döndürmedi.");
        var existing = imagesByPart(current);
        boolean changed = false;
        for (int i = 0; i < current.size(); i++) {
            var part = current.get(i);
            var bySlot = new HashMap<Integer, PartImage>();
            for (var image : existing.get(part.getId())) bySlot.put(image.getOrderIndex(), image);
            for (int slot = 1; slot <= IMAGES_PER_PART; slot++) {
                var image = bySlot.remove(slot);
                if (image == null) {
                    image = new PartImage();
                    image.setPart(part);
                    image.setOrderIndex(slot);
                } else if (Boolean.TRUE.equals(image.getManualPrompt())) {
                    continue;
                }
                var prompt = prompts.get(i).get(slot - 1).trim();
                if (!prompt.equals(image.getPrompt())) {
                    image.setPrompt(prompt);
                    image.setFile(null);
                    changed = true;
                }
                image.setManualPrompt(false);
                images.save(image);
            }
            // Fazla kalan sıralar (eski tek görselli düzenden kalma vb.) silinir
            if (!bySlot.isEmpty()) {
                images.deleteAll(bySlot.values());
                changed = true;
            }
        }
        if (changed) {
            var project = current.getFirst().getProject();
            PipelineState.invalidate(project, EnumSet.of(StepType.IMAGES));
            PipelineState.invalidateMediaDependents(project);
        }
    }
}
