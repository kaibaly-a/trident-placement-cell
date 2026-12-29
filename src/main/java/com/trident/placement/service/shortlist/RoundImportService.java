package com.trident.placement.service.shortlist;

import com.trident.placement.dto.admin.RoundImportDtos.*;
import com.trident.placement.entity.Admin;
import com.trident.placement.entity.Application;
import com.trident.placement.entity.Drive;
import com.trident.placement.entity.RoundShortlist;
import com.trident.placement.entity.Student;
import com.trident.placement.enums.ShortlistStatus;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.AdminApplicationRepository;
import com.trident.placement.repository.AdminDriveRepository;
import com.trident.placement.repository.AdminRepository;
import com.trident.placement.repository.RoundShortlistRepository;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.FinalResultRules;
import com.trident.placement.service.ShortlistService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Bulk entry of one round's results. Works on the same ROUND_SHORTLIST rows as the shortlisting page.
 *
 * Never matches by name, never touches students who are not listed, never changes a final result and
 * never sends notifications (the TPO does that separately).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RoundImportService {

    private static final int MAX_REMARK_BYTES = 500; // ROUND_SHORTLIST.REMARKS

    private static final Set<String> PASSED = Set.of("passed", "pass", "p", "qualified", "cleared", "clear",
            "selected", "shortlisted", "yes", "y");
    private static final Set<String> FAILED = Set.of("failed", "fail", "f", "not qualified", "not cleared",
            "not selected", "not shortlisted", "rejected", "disqualified", "no", "n");

    private final AdminDriveRepository drives;
    private final AdminApplicationRepository applications;
    private final RoundShortlistRepository results;
    private final StudentRepository students;
    private final AdminRepository admins;
    private final ShortlistService shortlist;

    // ── preview ──────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<PreviewRow> preview(Long driveId, PreviewRequest request) {
        List<InputRow> rows = request.getRows();
        if (rows == null || rows.isEmpty()) throw ApiException.badRequest("There are no rows to check.");
        if (rows.size() > SpreadsheetReader.MAX_ROWS) {
            throw ApiException.badRequest("Check at most " + SpreadsheetReader.MAX_ROWS + " rows at a time.");
        }
        List<String> rounds = shortlist.getAvailableRounds(driveId);
        String round = round(rounds, request.getRoundName());
        List<String> earlier = rounds.subList(0, rounds.indexOf(round));

        List<Application> apps = applications.findByDriveId(driveId);
        Map<String, Application> byRegdno = new HashMap<>();
        apps.forEach(a -> byRegdno.put(id(a.getRegdno()), a));
        Map<String, Student> people = studentsOf(apps);
        Map<String, Set<Application>> byEmail = new HashMap<>();
        for (Application a : apps) {
            Student s = people.get(a.getRegdno());
            if (s == null) continue;
            for (String mail : Arrays.asList(s.getEmail(), s.getMsUserPrincipalName())) {
                if (mail != null && !mail.isBlank()) byEmail.computeIfAbsent(email(mail), k -> new HashSet<>()).add(a);
            }
        }
        Map<Long, Map<String, ShortlistStatus>> current = new HashMap<>();
        results.findByDriveId(driveId).forEach(r -> current
                .computeIfAbsent(r.getApplication().getId(), k -> new HashMap<>()).put(r.getRound(), r.getStatus()));

        List<PreviewRow> out = new ArrayList<>();
        Map<Long, List<PreviewRow>> seen = new HashMap<>();
        for (InputRow in : rows) {
            boolean useEmail = id(in.getRegdno()).isEmpty();
            String entered = useEmail ? trim(in.getEmail()) : trim(in.getRegdno());
            PreviewRow row = PreviewRow.builder().line(in.getLine()).entered(entered).enteredResult(trim(in.getResult())).build();
            out.add(row);

            Set<Application> mailMatch = byEmail.getOrDefault(email(in.getEmail()), Set.of());
            Application app = !useEmail ? byRegdno.get(id(in.getRegdno()))
                    : mailMatch.size() == 1 ? mailMatch.iterator().next() : null;
            if (app == null) {
                row.setOutcome(Outcome.UNKNOWN);
                row.setMessage(entered.isEmpty() ? "No registration number in this row"
                        : mailMatch.size() > 1 && useEmail ? "Several applicants use this email address"
                        : "No applicant of this drive has this " + (useEmail ? "email address" : "registration number"));
                continue;
            }
            Student s = people.get(app.getRegdno());
            Map<String, ShortlistStatus> own = current.getOrDefault(app.getId(), Map.of());
            ShortlistStatus now = own.getOrDefault(round, ShortlistStatus.PENDING);
            row.setApplicationId(app.getId());
            row.setRegdno(app.getRegdno());
            row.setName(s == null ? app.getRegdno() : s.getName());
            row.setBranch(s == null ? null : s.getBranchCode());
            row.setCurrentStatus(now.name());
            row.setMatchedByEmail(useEmail);
            row.setRemarks(trim(in.getRemarks()).isEmpty() ? null : trim(in.getRemarks()));

            if (row.getEnteredResult().isEmpty()) {
                row.setOutcome(Outcome.BLANK);
                row.setMessage("No result entered");
                continue;
            }
            ShortlistStatus to = result(row.getEnteredResult());
            if (to == null) {
                row.setOutcome(Outcome.INVALID);
                row.setMessage("\"" + row.getEnteredResult() + "\" is not a known result");
                continue;
            }
            row.setNewStatus(to.name());
            if (tooLong(row.getRemarks())) {
                row.setOutcome(Outcome.INVALID);
                row.setMessage("The remarks are too long (500 characters at most)");
                continue;
            }
            seen.computeIfAbsent(app.getId(), k -> new ArrayList<>()).add(row);
            if (FinalResultRules.isFinal(app.getStatus())) {
                row.setOutcome(Outcome.LOCKED);
                row.setMessage("A final result is recorded. Reset it before changing this round");
                continue;
            }
            row.setOutcome(now == to ? Outcome.SAME : now == ShortlistStatus.PENDING ? Outcome.READY : Outcome.CHANGE);

            List<String> check = new ArrayList<>();
            if (to == ShortlistStatus.PASSED) {
                for (String r : earlier) {
                    ShortlistStatus st = own.getOrDefault(r, ShortlistStatus.PENDING);
                    if (st == ShortlistStatus.FAILED) check.add("Failed " + r.replace('_', ' '));
                    else if (st == ShortlistStatus.PENDING) check.add(r.replace('_', ' ') + " has no result yet");
                }
            }
            if (!useEmail && !mailMatch.isEmpty() && !mailMatch.contains(app)) check.add("The email in this row belongs to another applicant");
            if (!check.isEmpty()) row.setMessage(String.join("; ", check));
        }

        for (List<PreviewRow> same : seen.values()) {
            if (same.size() < 2) continue;
            boolean agree = same.stream().map(PreviewRow::getNewStatus).distinct().count() == 1;
            for (int i = agree ? 1 : 0; i < same.size(); i++) {
                PreviewRow r = same.get(i);
                if (r.getOutcome() == Outcome.LOCKED) continue;
                r.setOutcome(agree ? Outcome.DUPLICATE : Outcome.CONFLICT);
                r.setMessage(agree ? "Same as row " + same.get(0).getLine()
                        : "Listed with different results in rows " + same.stream().map(x -> String.valueOf(x.getLine()))
                        .collect(Collectors.joining(", ")) + ". Exclude the wrong ones");
            }
        }
        return out;
    }

    // ── apply ────────────────────────────────────────────────────────────────

    /** All or nothing. Every rule is checked again, because the preview only came from the browser. */
    @Transactional
    public ApplyResult apply(Long driveId, ApplyRequest request, String actor) {
        List<ApplyItem> items = request.getItems();
        if (items == null || items.isEmpty()) throw ApiException.badRequest("There are no results to apply.");
        if (items.size() > SpreadsheetReader.MAX_ROWS) {
            throw ApiException.badRequest("Apply at most " + SpreadsheetReader.MAX_ROWS + " results at a time.");
        }
        Drive drive = drives.findById(driveId).orElseThrow(() -> ApiException.notFound("Drive not found."));
        String round = round(shortlist.getAvailableRounds(driveId), request.getRoundName());
        Admin admin = admins.findByEmailIgnoreCase(actor).orElse(null);
        Map<Long, Application> apps = applications.findByDriveId(driveId).stream()
                .collect(Collectors.toMap(Application::getId, Function.identity()));
        Map<Long, RoundShortlist> existing = results.findByDriveIdAndRound(driveId, round).stream()
                .collect(Collectors.toMap(r -> r.getApplication().getId(), Function.identity()));

        LocalDateTime now = LocalDateTime.now();
        Set<Long> used = new HashSet<>();
        List<RoundShortlist> toSave = new ArrayList<>();
        List<String> changes = new ArrayList<>();
        int passed = 0;
        int replaced = 0;
        int moved = 0;
        for (ApplyItem item : items) {
            Application app = apps.get(item.getApplicationId());
            if (app == null) throw ApiException.badRequest("A student in this list has not applied to this drive.");
            if (!used.add(app.getId())) throw ApiException.badRequest(app.getRegdno() + " is listed more than once.");
            ShortlistStatus to = "PASSED".equals(item.getStatus()) ? ShortlistStatus.PASSED
                    : "FAILED".equals(item.getStatus()) ? ShortlistStatus.FAILED : null;
            if (to == null) throw ApiException.badRequest("Results must be PASSED or FAILED.");
            String remarks = trim(item.getRemarks()).isEmpty() ? null : trim(item.getRemarks());
            if (tooLong(remarks)) throw ApiException.badRequest("The remarks for " + app.getRegdno() + " are too long.");

            RoundShortlist record = existing.get(app.getId());
            ShortlistStatus from = record == null ? ShortlistStatus.PENDING : record.getStatus();
            if (FinalResultRules.isFinal(app.getStatus()) || !from.name().equals(item.getFromStatus())) {
                moved++;
                continue;
            }
            if (from == to) continue;
            if (from != ShortlistStatus.PENDING) {
                if (!Boolean.TRUE.equals(request.getReplaceExisting())) throw ApiException.conflict("Confirm that existing results may be replaced.");
                replaced++;
            }
            if (record == null) record = RoundShortlist.builder().drive(drive).application(app).round(round).build();
            record.setStatus(to);
            record.setRemarks(remarks);
            record.setUpdatedBy(admin);
            record.setDecidedAt(now);
            toSave.add(record);
            if (to == ShortlistStatus.PASSED) passed++;
            changes.add(app.getId() + ":" + from + ">" + to);
        }
        if (moved > 0) {
            throw ApiException.conflict(moved + (moved == 1 ? " result has" : " results have")
                    + " changed since you checked this list. Nothing was saved. Check the list again.");
        }
        try {
            results.saveAllAndFlush(toSave);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("Someone else is updating this round. Nothing was saved. Check the list again.");
        }
        log.info("Round results applied: drive={} round={} by={} count={} replaced={} changes={}",
                driveId, round, actor, toSave.size(), replaced, changes);
        return ApplyResult.builder().applied(toSave.size()).passed(passed).failed(toSave.size() - passed).replaced(replaced).build();
    }

    // ── template ─────────────────────────────────────────────────────────────

    /** Every applicant whose round can still change, with results already recorded filled in. */
    @Transactional(readOnly = true)
    public byte[] template(Long driveId, String roundName) {
        String round = round(shortlist.getAvailableRounds(driveId), roundName);
        List<Application> apps = applications.findByDriveId(driveId).stream()
                .filter(a -> !FinalResultRules.isFinal(a.getStatus()))
                .sorted(Comparator.comparing(Application::getRegdno)).toList();
        if (apps.isEmpty()) throw ApiException.conflict("There are no applicants whose results can be entered.");
        Map<String, Student> people = studentsOf(apps);
        Map<Long, RoundShortlist> existing = results.findByDriveIdAndRound(driveId, round).stream()
                .collect(Collectors.toMap(r -> r.getApplication().getId(), Function.identity()));

        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Results");
            CellStyle asText = wb.createCellStyle(); // keeps registration numbers exactly as they are
            asText.setDataFormat(wb.createDataFormat().getFormat("@"));
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);

            String[] headings = {"Registration Number", "Student Name", "Result", "Remarks"};
            int[] widths = {22, 34, 14, 40};
            Row head = sheet.createRow(0);
            for (int i = 0; i < headings.length; i++) {
                Cell c = head.createCell(i);
                c.setCellValue(headings[i]);
                c.setCellStyle(bold);
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            int n = 1;
            for (Application a : apps) {
                Row r = sheet.createRow(n++);
                Cell reg = r.createCell(0);
                reg.setCellValue(a.getRegdno());
                reg.setCellStyle(asText);
                Student s = people.get(a.getRegdno());
                r.createCell(1).setCellValue(s == null || s.getName() == null ? "" : s.getName());
                RoundShortlist rs = existing.get(a.getId());
                r.createCell(2).setCellValue(rs == null || rs.getStatus() == ShortlistStatus.PENDING ? ""
                        : rs.getStatus() == ShortlistStatus.PASSED ? "Passed" : "Failed");
                r.createCell(3).setCellValue(rs == null || rs.getRemarks() == null ? "" : rs.getRemarks());
            }
            DataValidationHelper dv = sheet.getDataValidationHelper();
            sheet.addValidationData(dv.createValidation(dv.createExplicitListConstraint(new String[]{"Passed", "Failed"}),
                    new CellRangeAddressList(1, apps.size(), 2, 2)));
            sheet.createFreezePane(0, 1);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("The template could not be created", e);
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static String round(List<String> rounds, String raw) {
        String name = trim(raw).toUpperCase(Locale.ROOT).replace(" ", "_");
        if (!rounds.contains(name)) throw ApiException.badRequest("Choose one of this drive's rounds.");
        return name;
    }

    private Map<String, Student> studentsOf(List<Application> apps) {
        List<String> ids = apps.stream().map(Application::getRegdno).distinct().toList();
        Map<String, Student> map = new HashMap<>();
        for (int i = 0; i < ids.size(); i += 900) { // Oracle: at most 1000 values per IN list
            students.findAllById(ids.subList(i, Math.min(i + 900, ids.size()))).forEach(s -> map.put(s.getRegdno(), s));
        }
        return map;
    }

    static ShortlistStatus result(String raw) {
        String v = trim(raw).toLowerCase(Locale.ROOT).replaceAll("[\\s_-]+", " ");
        return PASSED.contains(v) ? ShortlistStatus.PASSED : FAILED.contains(v) ? ShortlistStatus.FAILED : null;
    }

    private static boolean tooLong(String remarks) {
        return remarks != null && remarks.getBytes(StandardCharsets.UTF_8).length > MAX_REMARK_BYTES;
    }

    private static String id(String s) {
        return s == null ? "" : s.replaceAll("[\\s\\u00A0\\u200B]+", "").toUpperCase(Locale.ROOT);
    }

    private static String email(String s) {
        return trim(s).toLowerCase(Locale.ROOT);
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
