package com.trident.placement.service;

import com.trident.placement.dto.tpo.StudentMgmtDtos.ResumeExportSummary;
import com.trident.placement.dto.tpo.StudentMgmtDtos.Row;
import com.trident.placement.dto.tpo.StudentMgmtDtos.StudentSelection;
import com.trident.placement.entity.PlacementStudentDocument;
import com.trident.placement.entity.PlacementStudentDocument.Type;
import com.trident.placement.entity.PlacementStudentProfile;
import com.trident.placement.entity.PlacementStudentSkill;
import com.trident.placement.repository.PlacementStudentDocumentRepository;
import com.trident.placement.repository.PlacementStudentProfileRepository;
import com.trident.placement.repository.PlacementStudentSkillRepository;
import com.trident.placement.service.StudentWorkbook.Extra;
import com.trident.placement.service.student.StudentDocumentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * One ZIP to send to a company: Students.xlsx, and a "resumes" folder whose files the Excel links to.
 * Students without a resume stay in the list. The caller must be checked first (ResumeExportController).
 */
@Slf4j
@Service
public class ResumeExportService {

    static final int MAX_STUDENTS = 1000;
    private static final int IN_CHUNK = 900; // Oracle allows 1000 values in one IN list
    private static final String READ_ME = """
            Students.xlsx has the details of each student.

            1. Extract this ZIP first (right-click it, then "Extract All").
            2. Open Students.xlsx from the extracted folder.
            3. Click "View resume" in a student's row. If Excel asks, choose "Enable Editing" first.

            Keep Students.xlsx and the "resumes" folder together, or the links stop working.
            """.replace("\n", "\r\n");

    private final TpoStudentQueryService students;
    private final PlacementStudentDocumentRepository documentRows;
    private final PlacementStudentSkillRepository skillRows;
    private final PlacementStudentProfileRepository profileRows;
    private final StudentDocumentService documents;
    private final DataSize maxSize;

    public ResumeExportService(TpoStudentQueryService students, PlacementStudentDocumentRepository documentRows,
                               PlacementStudentSkillRepository skillRows, PlacementStudentProfileRepository profileRows,
                               StudentDocumentService documents,
                               @Value("${app.documents.max-export-size:300MB}") DataSize maxSize) {
        this.students = students;
        this.documentRows = documentRows;
        this.skillRows = skillRows;
        this.profileRows = profileRows;
        this.documents = documents;
        this.maxSize = maxSize;
    }

    /** What the file will contain, so the TPO sees who is missing before downloading. */
    public ResumeExportSummary summary(StudentSelection selection) {
        List<Row> rows = students.selectedRows(selection, MAX_STUDENTS);
        Map<String, PlacementStudentDocument> resumes = resumes(rows);
        return ResumeExportSummary.builder()
                .students(rows.size())
                .withResume(resumes.size())
                .resumeBytes(size(resumes))
                .withoutResume(rows.stream().filter(r -> !resumes.containsKey(r.getRegdno()))
                        .map(r -> r.getName() + " (" + r.getRegdno() + ")").toList())
                .build();
    }

    /** Writes the ZIP to a temporary file, so an error never leaves the TPO with half a file. The caller deletes it. */
    public Path export(StudentSelection selection, String actor) {
        List<Row> rows = students.selectedRows(selection, MAX_STUDENTS);
        Map<String, PlacementStudentDocument> resumes = resumes(rows);
        if (size(resumes) > maxSize.toBytes()) {
            throw new IllegalArgumentException("These resumes are larger than " + maxSize.toMegabytes()
                    + " MB together. Select fewer students.");
        }

        Map<String, String> files = new HashMap<>();
        Set<String> used = new HashSet<>();
        for (Row r : rows) {
            PlacementStudentDocument doc = resumes.get(r.getRegdno());
            if (doc == null) continue;
            String name = fileName(r.getRegdno(), r.getName());
            files.put(r.getRegdno(), "resumes/" + (used.add(name) ? name : name + "_" + doc.getId()) + ".pdf");
        }
        byte[] excel = StudentWorkbook.write(rows, extras(rows, files));

        Path zip = null;
        try {
            zip = Files.createTempFile("resume-export-", ".zip");
            try (OutputStream out = Files.newOutputStream(zip); ZipOutputStream z = new ZipOutputStream(out)) {
                add(z, "Students.xlsx", excel);
                add(z, "READ ME FIRST.txt", READ_ME.getBytes(StandardCharsets.UTF_8));
                for (Map.Entry<String, String> f : files.entrySet()) {
                    z.putNextEntry(new ZipEntry(f.getValue()));
                    try (InputStream in = documents.open(resumes.get(f.getKey()), actor, "STAFF_EXPORT")) {
                        in.transferTo(z);
                    }
                    z.closeEntry();
                }
            }
            log.info("{} exported {} students with {} resumes", actor, rows.size(), files.size());
            return zip;
        } catch (IOException | RuntimeException e) {
            delete(zip);
            if (e instanceof RuntimeException r) throw r;
            log.error("Resume export failed", e);
            throw new IllegalStateException("The file could not be prepared. Please try again.");
        }
    }

    /** ASCII only, so the Excel link and the file name are the same on every computer. */
    static String fileName(String regdno, String name) {
        String raw = java.text.Normalizer.normalize(regdno + "_" + (name == null ? "" : name), java.text.Normalizer.Form.NFD);
        String clean = raw.replaceAll("\\p{M}", "").replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_|_$", "");
        return clean.length() > 80 ? clean.substring(0, 80) : clean;
    }

    /** Current resumes whose file is really there, by registration number. */
    private Map<String, PlacementStudentDocument> resumes(List<Row> rows) {
        Map<String, PlacementStudentDocument> out = new HashMap<>();
        for (PlacementStudentDocument d : inChunks(rows,
                ids -> documentRows.findByRegdnoInAndDocumentTypeAndDeletedAtIsNull(ids, Type.RESUME.name()))) {
            if (documents.fileExists(d)) out.put(d.getRegdno(), d);
            else log.error("Stored file missing for document {}", d.getId());
        }
        return out;
    }

    private Map<String, Extra> extras(List<Row> rows, Map<String, String> files) {
        Map<String, String> skills = inChunks(rows, skillRows::findByRegdnoInOrderByCategoryDescNameAsc).stream()
                .collect(Collectors.groupingBy(PlacementStudentSkill::getRegdno,
                        Collectors.mapping(PlacementStudentSkill::getName, Collectors.joining(", "))));
        Map<String, PlacementStudentProfile> profiles = inChunks(rows, profileRows::findAllById).stream()
                .collect(Collectors.toMap(PlacementStudentProfile::getRegdno, Function.identity()));
        Map<String, Extra> out = new HashMap<>();
        for (Row r : rows) {
            PlacementStudentProfile p = profiles.get(r.getRegdno());
            out.put(r.getRegdno(), new Extra(skills.get(r.getRegdno()), p == null ? null : p.getLinkedinUrl(),
                    p == null ? null : p.getGithubUrl(), files.get(r.getRegdno())));
        }
        return out;
    }

    private static <T> List<T> inChunks(List<Row> rows, Function<Collection<String>, List<T>> find) {
        List<String> ids = rows.stream().map(Row::getRegdno).toList();
        List<T> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += IN_CHUNK) out.addAll(find.apply(ids.subList(i, Math.min(i + IN_CHUNK, ids.size()))));
        return out;
    }

    private static long size(Map<String, PlacementStudentDocument> resumes) {
        return resumes.values().stream().mapToLong(PlacementStudentDocument::getFileSize).sum();
    }

    private static void add(ZipOutputStream z, String name, byte[] content) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(content);
        z.closeEntry();
    }

    private static void delete(Path file) {
        try {
            if (file != null) Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Could not delete a temporary export file: {}", e.getMessage());
        }
    }
}
