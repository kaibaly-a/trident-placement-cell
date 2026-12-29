package com.trident.placement.service.eligibility;

import com.trident.placement.dto.admin.EligibilityDtos.BranchOption;
import com.trident.placement.dto.admin.EligibilityDtos.InstitutionOption;
import com.trident.placement.dto.admin.EligibilityDtos.LevelOption;
import com.trident.placement.dto.admin.EligibilityDtos.ProgramGroup;
import com.trident.placement.dto.admin.EligibilityDtos.ProgramSelection;
import com.trident.placement.entity.DriveEligibility;
import com.trident.placement.enums.Institution;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static com.trident.placement.enums.Institution.TACT;
import static com.trident.placement.enums.Institution.TAT;

/**
 * The programs each institution offers for placement: the only place to edit when a program or
 * branch is added. The form, validation and matching all read from here.
 *
 * Codes are what DRIVE_ELIGIBILITY stores and, where the ERP already has the branch, equal
 * STUDENT.BRANCH_CODE (CSE AIML = CSAIML, Mechanical = MECH). Aliases are other spellings accepted
 * from the ERP. Comparison ignores case, spaces and punctuation ("B.TECH." = "B.Tech").
 *
 * The ERP had no Diploma, Integrated M.Tech or TACT students when this was written, so their codes
 * must be checked against STUDENT.COURSE / BRANCH_CODE when those students are loaded.
 */
public final class ProgramCatalog {

    public record Branch(String code, String label, Set<String> keys) {
    }

    public record Level(Institution institution, String course, Set<String> keys, List<Branch> branches) {
    }

    /** One institution + level + branch, i.e. one DRIVE_ELIGIBILITY row. */
    public record Choice(Institution institution, String course, String branch) {
    }

    private static final List<Level> LEVELS = List.of(
            level(TAT, "B.Tech", Set.of(),
                    branch("CSE", "CSE"), branch("CSAIML", "CSE AIML", "CSEAIML"), branch("CSDS", "CSDS"),
                    branch("CST", "CST"), branch("CSIT", "CSIT"),
                    branch("EEE", "EEE"), branch("EEVD", "EEVD"), branch("ETC", "ETC"),
                    branch("MECH", "Mechanical"), branch("VLSI", "VLSI"),
                    branch("BIOTECH", "Biotech"), branch("CIVIL", "Civil")),
            level(TAT, "M.Tech", Set.of(),
                    branch("AIML", "AIML"), branch("CSE", "CSE"), branch("DS", "DS"), branch("EENVE", "EENVE"),
                    branch("ENVE", "ENVE"), branch("ETC", "ETC"), branch("ISE", "ISE"), branch("VLSI", "VLSI")),
            level(TAT, "Integrated M.Tech", Set.of("INTMTECH", "IMTECH"), branch("IMBT", "IMBT")),
            level(TAT, "Diploma", Set.of(),
                    branch("CIVIL", "Civil"), branch("DCIVIL", "D Civil"), branch("DEE", "DEE"), branch("DMECH", "DMech")),
            single(TAT, "MBA"),
            single(TAT, "MCA"),
            single(TACT, "BBA"),
            single(TACT, "BCA"),
            level(TACT, "B.Sc", Set.of("BSCBT"), branch("BSCBT", "BSCBT", "BT")),
            single(TACT, "MBA"),
            single(TACT, "MCA"),
            level(TACT, "M.Sc", Set.of("MSCBI", "MSCBT", "MSCMB"),
                    branch("MSCBI", "MScBI", "BI"), branch("MSCBT", "MScBT", "BT"), branch("MSCMB", "MScMB", "MB")));

    private ProgramCatalog() {
    }

    public static List<Level> levels() {
        return LEVELS;
    }

    public static Optional<Level> find(Institution institution, String course) {
        String k = key(course);
        return LEVELS.stream().filter(l -> l.institution() == institution && l.keys().contains(k)).findFirst();
    }

    /** Institutions that offer a course. One result means the course alone identifies the institution. */
    public static Set<Institution> offeredBy(String course) {
        String k = key(course);
        return LEVELS.stream().filter(l -> l.keys().contains(k)).map(Level::institution).collect(Collectors.toSet());
    }

    /**
     * Validates the TPO's choices and expands whole levels into their branches. Duplicates (for
     * example a level plus one of its branches) collapse; the result is in catalogue order.
     */
    public static List<Choice> expand(List<ProgramSelection> selections) {
        Set<Choice> chosen = new LinkedHashSet<>();
        for (ProgramSelection s : selections == null ? List.<ProgramSelection>of() : selections) {
            if (s == null) throw new IllegalArgumentException("Eligible programs contain an empty entry");
            Institution inst = Institution.parse(s.getInstitution())
                    .orElseThrow(() -> new IllegalArgumentException("Unknown institution: " + s.getInstitution()));
            Level level = find(inst, s.getCourse())
                    .orElseThrow(() -> new IllegalArgumentException(inst + " does not offer " + s.getCourse()));
            if (s.getBranch() == null || s.getBranch().isBlank()) {
                level.branches().forEach(b -> chosen.add(new Choice(inst, level.course(), b.code())));
            } else {
                String k = key(s.getBranch());
                Branch b = level.branches().stream().filter(x -> x.keys().contains(k)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException(
                                inst + " " + level.course() + " has no branch " + s.getBranch()));
                chosen.add(new Choice(inst, level.course(), b.code()));
            }
        }
        if (chosen.isEmpty()) throw new IllegalArgumentException("Select at least one eligible program or branch");
        List<Choice> ordered = new ArrayList<>();
        for (Level l : LEVELS) {
            for (Branch b : l.branches()) {
                Choice c = new Choice(l.institution(), l.course(), b.code());
                if (chosen.contains(c)) ordered.add(c);
            }
        }
        return ordered;
    }

    public static List<InstitutionOption> options() {
        return Arrays.stream(Institution.values())
                .map(i -> new InstitutionOption(i.name(), LEVELS.stream().filter(l -> l.institution() == i)
                        .map(l -> new LevelOption(l.course(), l.branches().stream()
                                .map(b -> new BranchOption(b.code(), b.label())).toList()))
                        .toList()))
                .toList();
    }

    /** Saved rows grouped for display. Old rows (no institution) stay visibly separate. */
    public static List<ProgramGroup> describe(List<DriveEligibility> rows, String driveCourse) {
        Map<List<String>, Set<String>> groups = new LinkedHashMap<>();
        for (DriveEligibility r : rows == null ? List.<DriveEligibility>of() : rows) {
            if (r.getBranchCode() == null) continue;
            String course = r.getCourse() != null ? r.getCourse() : driveCourse;
            groups.computeIfAbsent(Arrays.asList(r.getInstitution() == null ? null : r.getInstitution().name(), course),
                    k -> new LinkedHashSet<>()).add(r.getBranchCode().trim().toUpperCase(Locale.ROOT));
        }
        List<ProgramGroup> result = new ArrayList<>();
        groups.forEach((k, codes) -> {
            Level level = k.get(0) == null ? null : find(Institution.valueOf(k.get(0)), k.get(1)).orElse(null);
            List<BranchOption> branches = codes.stream().sorted(java.util.Comparator.comparingInt(c -> position(level, c)))
                    .map(c -> new BranchOption(c, label(level, c))).toList();
            result.add(ProgramGroup.builder().institution(k.get(0)).course(k.get(1)).branches(branches)
                    .allBranches(level != null && level.branches().stream().allMatch(b -> codes.contains(b.code())))
                    .build());
        });
        result.sort(java.util.Comparator.comparingInt(ProgramCatalog::position));
        return result;
    }

    /** Case, spaces and punctuation are not significant: "B.TECH." -> "BTECH". */
    public static String key(String value) {
        return value == null ? "" : value.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    private static int position(ProgramGroup g) {
        for (int i = 0; i < LEVELS.size(); i++) {
            Level l = LEVELS.get(i);
            if (l.institution().name().equals(g.getInstitution()) && l.course().equals(g.getCourse())) return i;
        }
        return LEVELS.size();
    }

    private static int position(Level level, String code) {
        if (level == null) return 0;
        for (int i = 0; i < level.branches().size(); i++) if (level.branches().get(i).code().equals(code)) return i;
        return level.branches().size();
    }

    private static String label(Level level, String code) {
        return level == null ? code : level.branches().stream().filter(b -> b.code().equals(code))
                .map(Branch::label).findFirst().orElse(code);
    }

    private static Level single(Institution i, String program) {
        return level(i, program, Set.of(), branch(program, program));
    }

    private static Level level(Institution i, String course, Set<String> aliases, Branch... branches) {
        return new Level(i, course, keys(course, aliases), List.of(branches));
    }

    private static Branch branch(String code, String label, String... aliases) {
        return new Branch(code, label, keys(code, Set.of(aliases)));
    }

    private static Set<String> keys(String main, Set<String> aliases) {
        Set<String> k = new LinkedHashSet<>(aliases);
        k.add(key(main));
        return Set.copyOf(k);
    }
}
