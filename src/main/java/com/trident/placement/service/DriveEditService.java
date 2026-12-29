package com.trident.placement.service;

import com.trident.placement.dto.admin.DriveEditDtos.*;
import com.trident.placement.dto.admin.EligibilityDtos.ProgramSelection;
import com.trident.placement.entity.*;
import com.trident.placement.enums.DriveStatus;
import com.trident.placement.enums.DriveType;
import com.trident.placement.enums.ShortlistStatus;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.*;
import com.trident.placement.service.eligibility.EligibilityMatcher;
import com.trident.placement.service.eligibility.EligibilityRules;
import com.trident.placement.service.eligibility.ProgramCatalog;
import com.trident.placement.service.student.StudentNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Editing a drive, also after it was published.
 *
 * What is protected: students who applied are never removed; rounds with results keep their name and
 * position (results are stored by round name); students the TPO left out by hand are not added back.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DriveEditService {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);
    private static final int IN_LIMIT = 900; // Oracle: at most 1000 values per IN list
    private static final int MAX_VALUE = 1000;
    private static final Set<String> DATES = Set.of("driveDate", "lastDate");

    private final AdminDriveRepository drives;
    private final DriveJDRepository jds;
    private final DriveEligibilityRepository eligibility;
    private final EligibleDriveRepository assigned;
    private final AdminApplicationRepository applications;
    private final RoundShortlistRepository results;
    private final StudentRepository students;
    private final StudentCgpaRepository cgpas;
    private final DriveChangeRepository history;
    private final EligibilityMatcher matcher;
    private final StudentNotificationService notifications;

    // ── fields ───────────────────────────────────────────────────────────────

    /** How a change is described to students: with its values, by name only, or not at all. */
    private enum Notice {VALUES, NAME}

    private record Field(String key, String label, Notice notice, Function<Form, String> text) {
    }

    /** The order is also the order of the review and of the message to students: dates first. */
    private static final List<Field> FIELDS = List.of(
            new Field("driveDate", "Drive date", Notice.VALUES, f -> date(f.getDriveDate())),
            new Field("lastDate", "Last date to apply", Notice.VALUES, f -> date(f.getLastDate())),
            new Field("companyName", "Company", Notice.VALUES, Form::getCompanyName),
            new Field("role", "Role", Notice.VALUES, Form::getRole),
            new Field("lpaPackage", "Package (LPA)", Notice.VALUES, f -> number(f.getLpaPackage())),
            new Field("driveType", "Drive type", Notice.VALUES, f -> f.getDriveType() == null ? null : f.getDriveType().replace('_', ' ')),
            new Field("jobLocation", "Job location", Notice.VALUES, Form::getJobLocation),
            new Field("employmentType", "Employment", Notice.VALUES, Form::getEmploymentType),
            new Field("workMode", "Work mode", Notice.VALUES, Form::getWorkMode),
            new Field("vacancies", "Vacancies", Notice.VALUES, Form::getVacancies),
            new Field("serviceAgreement", "Bond", Notice.VALUES, Form::getServiceAgreement),
            new Field("joining", "Joining", Notice.VALUES, Form::getJoining),
            new Field("selectionProcess", "Selection process", Notice.NAME, f -> steps(f.getSelectionProcess())),
            new Field("minimumCgpa", "Minimum CGPA", Notice.VALUES, f -> number(f.getMinimumCgpa())),
            new Field("eligiblePrograms", "Eligible programs", Notice.NAME, f -> programs(f.getEligiblePrograms())),
            new Field("passoutYear", "Pass-out year", Notice.VALUES, f -> f.getPassoutYear() == null ? null : f.getPassoutYear().toString()),
            new Field("minTenthPercent", "Minimum 10th %", Notice.VALUES, f -> number(f.getMinTenthPercent())),
            new Field("minTwelfthPercent", "Minimum 12th %", Notice.VALUES, f -> number(f.getMinTwelfthPercent())),
            new Field("minDiplomaPercent", "Minimum diploma %", Notice.VALUES, f -> number(f.getMinDiplomaPercent())),
            new Field("minGraduationPercent", "Minimum graduation %", Notice.VALUES, f -> number(f.getMinGraduationPercent())),
            new Field("backlogsAllowed", "Backlogs allowed", Notice.VALUES, f -> Boolean.TRUE.equals(f.getBacklogsAllowed()) ? "Yes" : "No"),
            new Field("aboutCompany", "About the company", Notice.NAME, Form::getAboutCompany),
            new Field("roleOverview", "Role overview", Notice.NAME, Form::getRoleOverview),
            new Field("requiredSkills", "Required skills", Notice.NAME, f -> join(f.getRequiredSkills(), ", ")),
            new Field("keyResponsibilities", "Responsibilities", Notice.NAME, f -> join(f.getKeyResponsibilities(), "; ")),
            new Field("whyJoin", "Why join", Notice.NAME, f -> join(f.getWhyJoin(), "; ")),
            new Field("website", "Website", Notice.NAME, Form::getWebsite),
            new Field("headquarters", "Headquarters", Notice.NAME, Form::getHeadquarters));

    private static final Set<String> ELIGIBILITY = Set.of("minimumCgpa", "eligiblePrograms", "passoutYear",
            "minTenthPercent", "minTwelfthPercent", "minDiplomaPercent", "minGraduationPercent");
    private static final Set<String> ON_DRIVE = Set.of("driveDate", "lastDate", "companyName", "role", "lpaPackage", "driveType");

    // ── read ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public State state(Long driveId) {
        Drive drive = drives.findById(driveId).orElseThrow(DriveEditService::notFound);
        List<DriveEligibility> rows = eligibility.findByDriveId(driveId);
        Form form = current(drive, jd(driveId), rows);
        boolean oldFormat = !rows.isEmpty() && form.getEligiblePrograms().isEmpty();
        return State.builder()
                .form(form).version(version(drive)).status(drive.getStatus().name())
                .applicants(applications.findByDriveId(driveId).size())
                .lockedRounds(lockedRounds(driveId, rounds(form)))
                .oldFormatPrograms(oldFormat ? ProgramCatalog.describe(rows, drive.getEligibleCourse()) : null)
                .build();
    }

    /** What saving this form would do. Nothing is saved. */
    @Transactional(readOnly = true)
    public Preview preview(Long driveId, Form form) {
        return plan(drives.findById(driveId).orElseThrow(DriveEditService::notFound), form).preview;
    }

    @Transactional(readOnly = true)
    public List<HistoryEntry> history(Long driveId) {
        Map<List<Object>, List<Change>> edits = new LinkedHashMap<>();
        for (DriveChange c : history.findByDriveIdOrderByCreatedAtDescIdAsc(driveId)) {
            edits.computeIfAbsent(List.of(c.getCreatedAt(), c.getActor()), k -> new ArrayList<>())
                    .add(new Change(c.getFieldName(), c.getFieldName(), c.getOldValue(), c.getNewValue()));
        }
        return edits.entrySet().stream().map(e -> new HistoryEntry(
                ((LocalDateTime) e.getKey().get(0)).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                (String) e.getKey().get(1), e.getValue())).toList();
    }

    // ── save ─────────────────────────────────────────────────────────────────

    /** All or nothing: the drive, its job details, the student list, the history and the messages. */
    @Transactional
    public SaveResult save(Long driveId, SaveRequest request, String actor) {
        Drive drive = drives.findLockedById(driveId).orElseThrow(DriveEditService::notFound);
        if (!version(drive).equals(request.getVersion())) {
            throw ApiException.conflict("This drive was changed by someone else while you were editing. Reload the page and make your changes again.");
        }
        Plan p = plan(drive, request.getForm());
        if (p.preview.getChanges().isEmpty()) throw ApiException.badRequest("Nothing was changed.");
        Set<String> changed = p.changed();
        Form form = p.form;
        LocalDateTime now = LocalDateTime.now();

        saveDrive(drive, form, changed, now);
        if (changed.contains("eligiblePrograms") || changed.contains("passoutYear")) saveRows(p);
        if (!ON_DRIVE.containsAll(changed)) saveJd(drive, p);
        if (changed.contains("selectionProcess")) {
            Set<String> gone = new HashSet<>(rounds(p.before));
            gone.removeAll(rounds(form));
            // Only untouched "pending" rows: plan() refused if any of these rounds had results.
            if (!gone.isEmpty()) results.deletePendingByDriveIdAndRounds(driveId, gone);
        }

        List<String> added = p.preview.getAdded().stream().map(StudentRef::getRegdno).toList();
        List<String> removed = p.preview.getRemoved().stream().map(StudentRef::getRegdno).toList();
        chunks(removed).forEach(c -> assigned.deleteByDriveIdAndRegdnos(driveId, c));
        if (!added.isEmpty()) {
            assigned.saveAllAndFlush(p.preview.getAdded().stream().map(s -> EligibleDrive.builder()
                    .regdno(s.getRegdno()).drive(drive).branchCode(s.getBranch() == null ? "" : s.getBranch().trim().toUpperCase(Locale.ROOT))
                    .build()).toList());
            notifications.driveAvailable(driveId, added);
        }

        List<Change> log = new ArrayList<>(p.preview.getChanges());
        if (!added.isEmpty() || !removed.isEmpty()) {
            log.add(new Change("students", "Eligible students", null, added.size() + " added, " + removed.size() + " removed"));
        }
        history.saveAll(log.stream().map(c -> DriveChange.builder().driveId(driveId).fieldName(c.getLabel())
                .oldValue(cut(c.getBefore())).newValue(cut(c.getAfter())).actor(actor).createdAt(now).build()).toList());

        int notified = Boolean.TRUE.equals(request.getNotifyStudents()) && !p.audience.isEmpty()
                ? notifications.driveUpdated(driveId, p.audience, notice(p.preview.getChanges())) : 0;
        DriveEditService.log.info("Drive {} edited by {}: fields={} added={} removed={} notified={}",
                driveId, actor, changed, added.size(), removed.size(), notified);
        return new SaveResult(p.preview.getChanges().size(), added.size(), removed.size(), notified);
    }

    private void saveDrive(Drive d, Form f, Set<String> changed, LocalDateTime now) {
        d.setCompanyName(f.getCompanyName());
        d.setRole(f.getRole());
        d.setDriveType(DriveType.valueOf(f.getDriveType()));
        d.setLpaPackage(f.getLpaPackage());
        d.setLastDate(f.getLastDate());
        d.setDriveDate(f.getDriveDate());
        d.setMinimumCgpa(f.getMinimumCgpa());
        d.setPassoutYear(f.getPassoutYear());
        d.setMinTenthPercent(f.getMinTenthPercent());
        d.setMinTwelfthPercent(f.getMinTwelfthPercent());
        d.setMinDiplomaPercent(f.getMinDiplomaPercent());
        d.setMinGraduationPercent(f.getMinGraduationPercent());
        if (changed.contains("aboutCompany")) d.setDescription(f.getAboutCompany());
        d.setUpdatedAt(now); // also when only the job details changed: this is the version checked above
        drives.save(d);
    }

    private void saveRows(Plan p) {
        if (p.form.getEligiblePrograms().isEmpty()) { // old format: only the year can have changed
            p.oldRows.stream().filter(r -> r.getPassoutYear() != null).forEach(r -> r.setPassoutYear(p.form.getPassoutYear()));
            eligibility.saveAll(p.oldRows);
            return;
        }
        p.drive.setEligibleCourse(p.newRows.get(0).getCourse());
        eligibility.deleteByDriveId(p.drive.getId());
        p.newRows.forEach(r -> r.setDrive(p.drive));
        eligibility.saveAll(p.newRows);
    }

    private void saveJd(Drive drive, Plan p) {
        Form f = p.form;
        Set<String> changed = p.changed();
        DriveJD jd = p.jd != null ? p.jd : DriveJD.builder().drive(drive).build();
        jd.setJobLocation(f.getJobLocation());
        jd.setEmploymentType(f.getEmploymentType());
        jd.setWorkMode(f.getWorkMode());
        jd.setVacancies(f.getVacancies());
        jd.setServiceAgreement(f.getServiceAgreement());
        jd.setJoining(f.getJoining());
        jd.setBacklogsAllowed(Boolean.TRUE.equals(f.getBacklogsAllowed()));
        jd.setAboutCompany(f.getAboutCompany());
        jd.setWebsite(f.getWebsite());
        jd.setHeadquarters(f.getHeadquarters());
        jd.setRoleOverview(f.getRoleOverview());
        jd.setRequiredSkills(join(f.getRequiredSkills(), "|"));
        jd.setKeyResponsibilities(join(f.getKeyResponsibilities(), "|"));
        jd.setWhyJoin(join(f.getWhyJoin(), "|"));
        // The job description repeats these for display
        if (p.jd == null || changed.contains("minimumCgpa")) jd.setCgpaCutoff(number(f.getMinimumCgpa()));
        if (changed.contains("eligiblePrograms")) {
            jd.setAllowedBranches(join(p.newRows.stream().map(DriveEligibility::getBranchCode).distinct().toList(), "|"));
            jd.setAllowedCourses(join(p.newRows.stream().map(DriveEligibility::getCourse).distinct().toList(), "|"));
        }
        if (changed.contains("selectionProcess")) {
            List<DriveJDSelectionStep> steps = jd.getSelectionSteps();
            List<Step> wanted = f.getSelectionProcess();
            steps.removeIf(Objects::isNull); // a gap in STEP_ORDER
            while (steps.size() > wanted.size()) steps.remove(steps.size() - 1);
            for (int i = 0; i < wanted.size(); i++) {
                if (i == steps.size()) steps.add(DriveJDSelectionStep.builder().driveJD(jd).build());
                steps.get(i).setDescription(wanted.get(i).getDescription());
                steps.get(i).setEliminationRound(wanted.get(i).isEliminationRound());
            }
        }
        jds.save(jd);
    }

    // ── plan ─────────────────────────────────────────────────────────────────

    private static final class Plan {
        Drive drive;
        DriveJD jd;
        Form before;
        Form form;
        List<DriveEligibility> oldRows;
        List<DriveEligibility> newRows;
        List<String> audience;
        Preview preview;

        Set<String> changed() {
            return preview.getChanges().stream().map(Change::getField).collect(Collectors.toSet());
        }
    }

    private Plan plan(Drive drive, Form raw) {
        if (raw == null) throw ApiException.badRequest("There is nothing to save.");
        Long id = drive.getId();
        Plan p = new Plan();
        p.drive = drive;
        p.jd = jd(id);
        p.oldRows = eligibility.findByDriveId(id);
        p.before = current(drive, p.jd, p.oldRows);
        p.form = normalize(raw);

        List<Change> changes = new ArrayList<>();
        for (Field f : FIELDS) {
            String before = f.text.apply(p.before);
            String after = f.text.apply(p.form);
            if (!Objects.equals(before, after)) changes.add(new Change(f.key, f.label, before, after));
        }
        p.preview = Preview.builder().changes(changes).added(List.of()).removed(List.of()).warnings(new ArrayList<>()).build();
        Set<String> changed = p.changed();
        validate(p.form, p.before, changed, !p.oldRows.isEmpty());
        if (changed.contains("selectionProcess")) checkRounds(id, p.before, p.form);

        p.newRows = p.form.getEligiblePrograms().isEmpty() ? p.oldRows.stream().map(r -> DriveEligibility.builder()
                        .branchCode(r.getBranchCode()).course(r.getCourse())
                        .passoutYear(r.getPassoutYear() == null ? null : p.form.getPassoutYear()).build()).toList()
                : ProgramCatalog.expand(p.form.getEligiblePrograms()).stream().map(c -> DriveEligibility.builder()
                        .institution(c.institution()).course(c.course()).branchCode(c.branch())
                        .passoutYear(p.form.getPassoutYear()).build()).toList();

        List<Application> apps = applications.findByDriveId(id);
        Set<String> listed = assigned.findByDriveId(id).stream().map(EligibleDrive::getRegdno).collect(Collectors.toCollection(LinkedHashSet::new));
        boolean published = drive.getStatus() != DriveStatus.DRAFT; // publishing builds a draft's list from scratch
        if (published && !Collections.disjoint(changed, ELIGIBILITY)) studentEffect(p, apps, listed);

        audience(p, apps, listed, published);
        warnings(p, apps, changed, published);
        return p;
    }

    /**
     * Compares who qualified under the old rule with who qualifies under the new one. Students whose
     * answer is the same either way are left alone, so the TPO's own additions and removals stay.
     */
    private void studentEffect(Plan p, List<Application> apps, Set<String> listed) {
        Drive old = rule(p.before, p.drive.getEligibleCourse());
        Drive next = rule(p.form, p.form.getEligiblePrograms().isEmpty() ? p.drive.getEligibleCourse() : p.newRows.get(0).getCourse());
        List<EligibilityMatcher.Match> oldMatches = matcher.findMatching(old, p.oldRows);
        List<EligibilityMatcher.Match> newMatches = matcher.findMatching(next, p.newRows);
        Map<String, BigDecimal> cgpa = cgpas(oldMatches, newMatches);
        Set<String> before = qualified(oldMatches, old, cgpa).keySet();
        Map<String, Student> after = qualified(newMatches, next, cgpa);
        Set<String> applied = apps.stream().map(Application::getRegdno).collect(Collectors.toSet());

        p.preview.setAdded(after.values().stream()
                .filter(s -> !before.contains(s.getRegdno()) && !listed.contains(s.getRegdno()) && !applied.contains(s.getRegdno()))
                .map(DriveEditService::ref).toList());
        Set<String> lost = before.stream().filter(r -> !after.containsKey(r)).collect(Collectors.toSet());
        p.preview.setApplicantsKept((int) lost.stream().filter(applied::contains).count());
        List<String> leaving = lost.stream().filter(r -> listed.contains(r) && !applied.contains(r)).sorted().toList();
        List<StudentRef> removed = new ArrayList<>();
        chunks(leaving).forEach(c -> students.findAllById(c).forEach(s -> removed.add(ref(s))));
        removed.sort(Comparator.comparing(StudentRef::getRegdno));
        p.preview.setRemoved(removed);
    }

    private static Map<String, Student> qualified(List<EligibilityMatcher.Match> matches, Drive rule, Map<String, BigDecimal> cgpa) {
        Map<String, Student> ok = new LinkedHashMap<>();
        for (EligibilityMatcher.Match m : matches) {
            Student s = m.student();
            BigDecimal score = cgpa.get(s.getRegdno());
            if (score == null || score.compareTo(rule.getMinimumCgpa()) < 0) continue;
            if (!EligibilityRules.checksYear(m.row(), rule) && !CgpaEligibilityService.admittedThreeYearsAgo(s)) continue;
            ok.put(s.getRegdno(), s);
        }
        return ok;
    }

    private Map<String, BigDecimal> cgpas(List<EligibilityMatcher.Match> a, List<EligibilityMatcher.Match> b) {
        Set<String> ids = new LinkedHashSet<>();
        a.forEach(m -> ids.add(m.student().getRegdno()));
        b.forEach(m -> ids.add(m.student().getRegdno()));
        Map<String, BigDecimal> map = new HashMap<>();
        chunks(ids).forEach(c -> cgpas.findByRegdnoIn(c).forEach(x -> map.put(x.getRegdno(), x.getCgpa())));
        return map;
    }

    private static Drive rule(Form f, String course) {
        return Drive.builder().eligibleCourse(course).passoutYear(f.getPassoutYear()).minimumCgpa(f.getMinimumCgpa())
                .minTenthPercent(f.getMinTenthPercent()).minTwelfthPercent(f.getMinTwelfthPercent())
                .minDiplomaPercent(f.getMinDiplomaPercent()).minGraduationPercent(f.getMinGraduationPercent()).build();
    }

    /**
     * A new last date concerns everyone who can still apply; anything else only the applicants. Students
     * with a final result, students leaving the list and students just added (told separately) are left out.
     */
    private static void audience(Plan p, List<Application> apps, Set<String> listed, boolean published) {
        Set<String> to = new LinkedHashSet<>();
        if (published) {
            if (p.changed().contains("lastDate")) to.addAll(listed);
            p.preview.getRemoved().forEach(s -> to.remove(s.getRegdno()));
            apps.forEach(a -> {
                if (FinalResultRules.isFinal(a.getStatus())) to.remove(a.getRegdno());
                else to.add(a.getRegdno());
            });
        }
        p.audience = List.copyOf(to);
        p.preview.setAudience(to.size());
        p.preview.setNotifyByDefault(!to.isEmpty() && !Collections.disjoint(p.changed(), DATES));
    }

    private static void warnings(Plan p, List<Application> apps, Set<String> changed, boolean published) {
        List<String> w = p.preview.getWarnings();
        if (changed.contains("companyName") && !apps.isEmpty()) {
            w.add("Students have already applied to " + p.before.getCompanyName() + ". The new name also appears in their applications and offers.");
        }
        if (p.form.getDriveDate() != null && !Collections.disjoint(changed, DATES)) {
            if (p.form.getDriveDate().isBefore(p.form.getLastDate())) w.add("The drive date is before the last date to apply.");
            if (p.form.getDriveDate().isBefore(LocalDate.now())) w.add("The drive date is in the past.");
        }
        if (p.drive.getStatus() == DriveStatus.CLOSED && changed.contains("lastDate")) {
            w.add("This drive is closed. A new last date does not reopen it.");
        }
        if (p.preview.getApplicantsKept() > 0) {
            w.add(p.preview.getApplicantsKept() + " applicant(s) no longer meet the eligibility. They stay in the drive.");
        }
        if (changed.contains("selectionProcess") && !rounds(p.before).equals(rounds(p.form))
                && apps.stream().anyMatch(a -> FinalResultRules.isFinal(a.getStatus()))) {
            w.add("Some applicants already have a final result. It does not change when rounds change.");
        }
        if (published && !Collections.disjoint(changed, ELIGIBILITY)) {
            w.add("Students without a recorded CGPA are neither added nor removed.");
        }
    }

    // ── rules ────────────────────────────────────────────────────────────────

    private static void validate(Form f, Form before, Set<String> changed, boolean hasRows) {
        required(f.getCompanyName(), "Company name");
        required(f.getRole(), "Role");
        required(f.getDriveType(), "Drive type");
        try {
            DriveType.valueOf(f.getDriveType());
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Choose a valid drive type.");
        }
        if (changed.contains("lpaPackage")) between(f.getLpaPackage(), "Package", "999.99");
        required(f.getMinimumCgpa(), "Minimum CGPA");
        if (changed.contains("minimumCgpa")) between(f.getMinimumCgpa(), "Minimum CGPA", "10");
        required(f.getLastDate(), "Last date to apply");
        // A drive whose last date has passed can still be edited, but a new last date must be usable.
        if (changed.contains("lastDate") && f.getLastDate().isBefore(LocalDate.now())) {
            throw ApiException.badRequest("The last date to apply cannot be in the past.");
        }
        if (changed.contains("passoutYear")) {
            required(f.getPassoutYear(), "Pass-out year");
            if (f.getPassoutYear() < 2000 || f.getPassoutYear() > 2100) throw ApiException.badRequest("Enter a valid pass-out year.");
        }
        if (changed.contains("eligiblePrograms") && f.getEligiblePrograms().isEmpty() && hasRows && !before.getEligiblePrograms().isEmpty()) {
            throw ApiException.badRequest("Select at least one eligible program or branch.");
        }
        for (var m : Arrays.asList(f.getMinTenthPercent(), f.getMinTwelfthPercent(), f.getMinDiplomaPercent(), f.getMinGraduationPercent())) {
            if (m != null) between(m, "A minimum percentage", "100");
        }
        if (f.getEligiblePrograms().size() > 200) throw ApiException.badRequest("Too many eligible programs.");
        // Text columns are measured in bytes in this database
        fits(f.getCompanyName(), "Company name", 200);
        fits(f.getRole(), "Role", 150);
        fits(f.getJobLocation(), "Job location", 255);
        fits(f.getEmploymentType(), "Employment", 50);
        fits(f.getWorkMode(), "Work mode", 50);
        fits(f.getVacancies(), "Vacancies", 100);
        fits(f.getServiceAgreement(), "Bond", 255);
        fits(f.getJoining(), "Joining", 255);
        fits(f.getWebsite(), "Website", 255);
        fits(f.getHeadquarters(), "Headquarters", 255);
        fits(f.getAboutCompany(), "About the company", 2000);
        fits(f.getRoleOverview(), "Role overview", 2000);
        fits(join(f.getRequiredSkills(), "|"), "Required skills", 1000);
        fits(join(f.getKeyResponsibilities(), "|"), "Responsibilities", 2000);
        fits(join(f.getWhyJoin(), "|"), "Why join", 1000);
        if (f.getSelectionProcess().size() > 10) throw ApiException.badRequest("Use at most 10 selection steps.");
        f.getSelectionProcess().forEach(s -> fits(s.getDescription(), "A selection step", 255));
    }

    private void checkRounds(Long driveId, Form before, Form form) {
        List<String> old = rounds(before);
        List<String> next = rounds(form);
        if (new HashSet<>(next).size() != next.size()) throw ApiException.badRequest("Two elimination rounds have the same name.");
        if (next.contains(FinalResultRules.FINAL_ROUND)) throw ApiException.badRequest("\"Final result\" cannot be used as a round name.");
        int locked = lockedRounds(driveId, old);
        if (next.size() < locked || !next.subList(0, locked).equals(old.subList(0, locked))) {
            throw ApiException.conflict("Rounds that already have results cannot be renamed, moved or removed: "
                    + old.subList(0, locked).stream().map(r -> r.replace('_', ' ')).collect(Collectors.joining(", ")) + ".");
        }
    }

    /** How many rounds, counted from the first, must stay because they or a later one have results. */
    private int lockedRounds(Long driveId, List<String> rounds) {
        Set<String> decided = results.findByDriveId(driveId).stream()
                .filter(r -> r.getStatus() != ShortlistStatus.PENDING).map(RoundShortlist::getRound).collect(Collectors.toSet());
        return IntStream.range(0, rounds.size()).filter(i -> decided.contains(rounds.get(i))).map(i -> i + 1).max().orElse(0);
    }

    /** Same names as ShortlistServiceImpl.getAvailableRounds */
    private static List<String> rounds(Form f) {
        return f.getSelectionProcess().stream().filter(Step::isEliminationRound)
                .map(s -> s.getDescription().trim().toUpperCase().replace(" ", "_")).toList();
    }

    // ── form ─────────────────────────────────────────────────────────────────

    private static Form current(Drive d, DriveJD jd, List<DriveEligibility> rows) {
        Form.FormBuilder f = Form.builder()
                .companyName(d.getCompanyName()).role(d.getRole()).driveType(d.getDriveType().name())
                .lpaPackage(d.getLpaPackage()).lastDate(d.getLastDate()).driveDate(d.getDriveDate())
                .minimumCgpa(d.getMinimumCgpa()).passoutYear(d.getPassoutYear())
                .minTenthPercent(d.getMinTenthPercent()).minTwelfthPercent(d.getMinTwelfthPercent())
                .minDiplomaPercent(d.getMinDiplomaPercent()).minGraduationPercent(d.getMinGraduationPercent())
                .aboutCompany(d.getDescription())
                .eligiblePrograms(rows.stream().filter(r -> r.getInstitution() != null)
                        .map(r -> new ProgramSelection(r.getInstitution().name(),
                                r.getCourse() != null ? r.getCourse() : d.getEligibleCourse(), r.getBranchCode())).toList());
        if (jd != null) {
            f.jobLocation(jd.getJobLocation()).employmentType(jd.getEmploymentType()).workMode(jd.getWorkMode())
                    .vacancies(jd.getVacancies()).serviceAgreement(jd.getServiceAgreement()).joining(jd.getJoining())
                    .backlogsAllowed(jd.getBacklogsAllowed()).website(jd.getWebsite()).headquarters(jd.getHeadquarters())
                    .roleOverview(jd.getRoleOverview()).requiredSkills(split(jd.getRequiredSkills()))
                    .keyResponsibilities(split(jd.getKeyResponsibilities())).whyJoin(split(jd.getWhyJoin()))
                    .selectionProcess(jd.getSelectionSteps().stream().filter(Objects::nonNull)
                            .map(s -> new Step(s.getDescription(), s.isEliminationRound())).toList());
            if (jd.getAboutCompany() != null) f.aboutCompany(jd.getAboutCompany());
        }
        return normalize(f.build());
    }

    /** The same text for the same meaning, so that 6.5 and 6.50 or an extra space are not a change. */
    private static Form normalize(Form f) {
        return f.toBuilder()
                .companyName(clean(f.getCompanyName())).role(clean(f.getRole()))
                .driveType(clean(f.getDriveType()) == null ? null : clean(f.getDriveType()).toUpperCase(Locale.ROOT))
                .jobLocation(clean(f.getJobLocation())).employmentType(clean(f.getEmploymentType())).workMode(clean(f.getWorkMode()))
                .vacancies(clean(f.getVacancies())).serviceAgreement(clean(f.getServiceAgreement())).joining(clean(f.getJoining()))
                .backlogsAllowed(Boolean.TRUE.equals(f.getBacklogsAllowed()))
                .aboutCompany(clean(f.getAboutCompany())).website(clean(f.getWebsite())).headquarters(clean(f.getHeadquarters()))
                .roleOverview(clean(f.getRoleOverview()))
                .requiredSkills(clean(f.getRequiredSkills())).keyResponsibilities(clean(f.getKeyResponsibilities())).whyJoin(clean(f.getWhyJoin()))
                .eligiblePrograms(f.getEligiblePrograms() == null ? List.of() : f.getEligiblePrograms())
                .selectionProcess(f.getSelectionProcess() == null ? List.of() : f.getSelectionProcess().stream()
                        .filter(s -> s != null && clean(s.getDescription()) != null)
                        .map(s -> new Step(clean(s.getDescription()), s.isEliminationRound())).toList())
                .build();
    }

    // ── text ─────────────────────────────────────────────────────────────────

    /** "Drive date: 05 Jan 2027 (was 02 Jan 2027); Selection process" */
    private static String notice(List<Change> changes) {
        Map<String, Notice> how = FIELDS.stream().collect(Collectors.toMap(Field::key, Field::notice));
        return cut(changes.stream().map(c -> how.get(c.getField()) == Notice.NAME ? c.getLabel()
                : c.getLabel() + ": " + (c.getAfter() == null ? "removed" : c.getAfter())
                + (c.getBefore() == null ? "" : " (was " + c.getBefore() + ")")).collect(Collectors.joining("; ")));
    }

    private static String programs(List<ProgramSelection> selections) {
        if (selections.isEmpty()) return null;
        Map<String, List<String>> levels = new LinkedHashMap<>();
        ProgramCatalog.expand(selections).forEach(c -> levels
                .computeIfAbsent(c.institution() + " " + c.course(), k -> new ArrayList<>()).add(c.branch()));
        return levels.entrySet().stream().map(e -> {
            // "TACT MBA", not "TACT MBA: MBA"
            boolean single = e.getValue().size() == 1 && e.getKey().endsWith(" " + e.getValue().get(0));
            return single ? e.getKey() : e.getKey() + ": " + String.join(", ", e.getValue());
        }).collect(Collectors.joining("; "));
    }

    private static String steps(List<Step> steps) {
        if (steps.isEmpty()) return null;
        return IntStream.range(0, steps.size()).mapToObj(i -> (i + 1) + ". " + steps.get(i).getDescription()
                + (steps.get(i).isEliminationRound() ? " (elimination)" : "")).collect(Collectors.joining("; "));
    }

    private static String date(LocalDate d) {
        return d == null ? null : d.format(DATE);
    }

    private static String number(BigDecimal n) {
        return n == null ? null : n.signum() == 0 ? "0" : n.stripTrailingZeros().toPlainString();
    }

    private static String clean(String s) {
        return s == null || s.isBlank() ? null : s.replace("\r\n", "\n").trim();
    }

    /** "|" separates the values in the database. */
    private static List<String> clean(List<String> list) {
        return list == null ? List.of() : list.stream().map(DriveEditService::clean).filter(Objects::nonNull)
                .map(s -> s.replace('|', '/')).toList();
    }

    private static List<String> split(String s) {
        return s == null ? List.of() : Arrays.asList(s.split("\\|"));
    }

    private static String join(List<String> list, String separator) {
        return list == null || list.isEmpty() ? null : String.join(separator, list);
    }

    private static String cut(String s) {
        return s == null || s.length() <= MAX_VALUE ? s : s.substring(0, MAX_VALUE - 1) + "…";
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private DriveJD jd(Long driveId) {
        return jds.findByDriveIdWithSteps(driveId).orElse(null);
    }

    private static String version(Drive d) {
        return String.valueOf(d.getUpdatedAt());
    }

    private static StudentRef ref(Student s) {
        return new StudentRef(s.getRegdno(), s.getName(), s.getBranchCode());
    }

    private static List<List<String>> chunks(Collection<String> ids) {
        List<String> all = List.copyOf(ids);
        List<List<String>> parts = new ArrayList<>();
        for (int i = 0; i < all.size(); i += IN_LIMIT) parts.add(all.subList(i, Math.min(i + IN_LIMIT, all.size())));
        return parts;
    }

    private static void required(Object value, String label) {
        if (value == null) throw ApiException.badRequest(label + " is required.");
    }

    private static void between(BigDecimal n, String label, String max) {
        if (n == null || n.signum() <= 0 || n.compareTo(new BigDecimal(max)) > 0 || n.stripTrailingZeros().scale() > 2) {
            throw ApiException.badRequest(label + " must be above 0 and at most " + max + ", with up to 2 decimals.");
        }
    }

    private static void fits(String s, String label, int bytes) {
        if (s != null && s.getBytes(StandardCharsets.UTF_8).length > bytes) {
            throw ApiException.badRequest(label + " is too long (about " + bytes + " characters at most).");
        }
    }

    private static ApiException notFound() {
        return ApiException.notFound("Drive not found.");
    }
}
