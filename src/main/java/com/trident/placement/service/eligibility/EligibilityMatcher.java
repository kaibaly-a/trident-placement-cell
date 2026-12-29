package com.trident.placement.service.eligibility;

import com.trident.placement.entity.Drive;
import com.trident.placement.entity.DriveEligibility;
import com.trident.placement.entity.Student;
import com.trident.placement.entity.StudentCareer;
import com.trident.placement.repository.DriveEligibilityRepository;
import com.trident.placement.repository.StudentCareerRepository;
import com.trident.placement.repository.StudentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Finds the students who satisfy {@link EligibilityRules} for a drive. */
@Component
@RequiredArgsConstructor
public class EligibilityMatcher {

    /** Oracle allows at most 1000 values in one IN list. */
    private static final int CHUNK = 900;

    private final StudentRepository students;
    private final StudentCareerRepository careers;
    private final DriveEligibilityRepository eligibility;

    /** row = the eligibility row that matched. */
    public record Match(Student student, StudentCareer career, DriveEligibility row) {
    }

    /** Every student who qualifies, once each, however many rows they match. */
    public List<Match> findMatching(Drive drive) {
        return findMatching(drive, eligibility.findByDriveId(drive.getId()));
    }

    /** The same for rows that are not saved (yet). */
    public List<Match> findMatching(Drive drive, List<DriveEligibility> rows) {
        Map<String, Student> found = new LinkedHashMap<>();
        Map<Long, List<Student>> byYear = new HashMap<>();
        for (DriveEligibility row : rows) {
            for (Student s : candidates(row, drive, byYear)) {
                if (s.getRegdno() != null && !s.getRegdno().isBlank()) found.putIfAbsent(s.getRegdno(), s);
            }
        }
        List<Match> matched = new ArrayList<>();
        for (Student s : found.values()) {
            EligibilityRules.matchingRow(s, rows, drive).ifPresent(r -> matched.add(new Match(s, null, r)));
        }
        Map<String, StudentCareer> marks = careersOf(matched.stream().map(m -> m.student().getRegdno()).toList());
        return matched.stream()
                .map(m -> new Match(m.student(), marks.get(m.student().getRegdno()), m.row()))
                .filter(m -> EligibilityRules.meetsMarks(m.career(), drive))
                .toList();
    }

    public Map<String, StudentCareer> careersOf(Collection<String> regdnos) {
        List<String> ids = new ArrayList<>(regdnos);
        Map<String, StudentCareer> result = new HashMap<>();
        for (int i = 0; i < ids.size(); i += CHUNK) {
            careers.findAllById(ids.subList(i, Math.min(i + CHUNK, ids.size())))
                    .forEach(c -> result.put(c.getRegdno(), c));
        }
        return result;
    }

    private List<Student> candidates(DriveEligibility row, Drive drive, Map<Long, List<Student>> byYear) {
        Long year = EligibilityRules.year(row, drive);
        if (EligibilityRules.checksYear(row, drive)) return byYear.computeIfAbsent(year, students::findByDegreeYop);
        if (row.getInstitution() != null || row.getBranchCode() == null) return List.of();
        return students.findStudentsForPreviewByBranch(Set.of(row.getBranchCode().trim().toUpperCase(Locale.ROOT)));
    }
}
