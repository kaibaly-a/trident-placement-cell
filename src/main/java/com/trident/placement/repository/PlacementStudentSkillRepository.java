package com.trident.placement.repository;

import com.trident.placement.entity.PlacementStudentSkill;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PlacementStudentSkillRepository extends JpaRepository<PlacementStudentSkill, Long> {

    List<PlacementStudentSkill> findByRegdnoOrderByCategoryAscNameAsc(String regdno);

    /** Technical skills first. */
    List<PlacementStudentSkill> findByRegdnoInOrderByCategoryDescNameAsc(Collection<String> regdnos);

    Optional<PlacementStudentSkill> findByIdAndRegdno(Long id, String regdno);

    @Query("""
            SELECT COUNT(skill) > 0 FROM PlacementStudentSkill skill
            WHERE skill.regdno = :regdno AND skill.skillKey = :skillKey
            """)
    boolean existsByRegdnoAndSkillKey(@Param("regdno") String regdno,
                                      @Param("skillKey") String skillKey);

    @Query("""
            SELECT COUNT(skill) > 0 FROM PlacementStudentSkill skill
            WHERE skill.regdno = :regdno AND skill.skillKey = :skillKey AND skill.id <> :id
            """)
    boolean existsByRegdnoAndSkillKeyAndIdNot(@Param("regdno") String regdno,
                                              @Param("skillKey") String skillKey,
                                              @Param("id") Long id);

    long countByRegdno(String regdno);
}
