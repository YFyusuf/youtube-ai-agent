package com.curiosity.agent_backend.repository;

import com.curiosity.agent_backend.domain.PartImage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PartImageRepository extends JpaRepository<PartImage, Long> {

    // Bölümlerin görselleri sırayla; part da yüklenir (işlem dışında lazy patlamasın)
    @Query("select i from PartImage i join fetch i.part p where p.id in :partIds order by p.orderIndex, i.orderIndex")
    List<PartImage> findForParts(Collection<Long> partIds);

    @Query("select i.part.id from PartImage i where i.id = :id")
    Optional<Long> partId(Long id);

    // Tek görsel üretimi işlem dışında sürer: part ve proje birlikte yüklenir
    @Query("select i from PartImage i join fetch i.part p join fetch p.project where i.id = :id")
    Optional<PartImage> findWithPartById(Long id);

    // Yeniden bölmede eski bölümlerle birlikte görselleri de silinir
    @Modifying
    @Query("delete from PartImage i where i.part.id in (select p.id from ScriptPart p where p.project.id = :projectId)")
    void deleteByProject(Long projectId);
}
