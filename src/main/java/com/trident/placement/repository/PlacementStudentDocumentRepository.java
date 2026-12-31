package com.trident.placement.repository;

import com.trident.placement.entity.PlacementStudentDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PlacementStudentDocumentRepository extends JpaRepository<PlacementStudentDocument, Long> {

    /** Active documents of one student, newest first. */
    List<PlacementStudentDocument> findByRegdnoAndDeletedAtIsNullOrderByUploadedAtDesc(String regdno);

    /** Ownership-checked lookup: a document of another student is simply "not found". */
    Optional<PlacementStudentDocument> findByIdAndRegdnoAndDeletedAtIsNull(Long id, String regdno);

    List<PlacementStudentDocument> findByRegdnoAndDocumentTypeAndDeletedAtIsNullOrderByUploadedAtDesc(
            String regdno, String documentType);

    List<PlacementStudentDocument> findByRegdnoInAndDocumentTypeAndDeletedAtIsNull(Collection<String> regdnos, String documentType);

    long countByRegdnoAndDocumentTypeAndDeletedAtIsNull(String regdno, String documentType);

    boolean existsByRegdnoAndDocumentTypeAndChecksumSha256AndDeletedAtIsNull(String regdno, String documentType, String checksum);
}
