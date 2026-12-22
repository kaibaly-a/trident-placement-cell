package com.trident.placement.service.student;

import com.trident.placement.entity.PlacementStudentDocument;
import com.trident.placement.entity.PlacementStudentDocument.Type;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.PlacementStudentDocumentRepository;
import com.trident.placement.storage.LocalFileStorageService;
import com.trident.placement.storage.UploadValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StudentDocumentServiceTest {

    private static final String ME = "2101289370";

    @TempDir
    Path tmp;

    private PlacementStudentDocumentRepository repo;
    private LocalFileStorageService storage;
    private PlatformTransactionManager txManager;

    @BeforeEach
    void setUp() throws IOException {
        repo = mock(PlacementStudentDocumentRepository.class);
        storage = new LocalFileStorageService(tmp.toString());
        txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    }

    private StudentDocumentService service(boolean canDeleteResume) {
        return new StudentDocumentService(repo, storage, new UploadValidator(DataSize.ofMegabytes(1), DataSize.ofMegabytes(1)),
                txManager, 20, canDeleteResume, true, true, true);
    }

    private static byte[] pdf(String marker) {
        return ("%PDF-1.4\n% " + marker + "\ntrailer << >>\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1);
    }

    private long filesOnDisk() throws IOException {
        try (Stream<Path> s = Files.walk(tmp)) {
            return s.filter(Files::isRegularFile).count();
        }
    }

    @Test
    void failedDatabaseSaveLeavesNoOrphanedFile() throws IOException {
        when(repo.findByRegdnoAndDocumentTypeAndDeletedAtIsNullOrderByUploadedAtDesc(anyString(), anyString()))
                .thenReturn(List.of());
        when(repo.saveAndFlush(any())).thenThrow(new RuntimeException("ORA-00001"));

        ApiException e = assertThrows(ApiException.class,
                () -> service(false).upload(ME, Type.RESUME, pdf("a"), "cv.pdf", null, "me@x"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, e.getStatus());
        assertEquals(0, filesOnDisk());
    }

    @Test
    void replacingResumeMarksOldRowAndRemovesOldFileAfterCommit() throws IOException {
        String oldKey = "students/" + ME + "/resume/old.pdf";
        storage.store(oldKey, pdf("old"));
        PlacementStudentDocument old = PlacementStudentDocument.builder().id(1L).regdno(ME)
                .documentType("RESUME").storageKey(oldKey).checksumSha256("different").build();
        when(repo.findByRegdnoAndDocumentTypeAndDeletedAtIsNullOrderByUploadedAtDesc(ME, "RESUME"))
                .thenReturn(List.of(old));
        when(repo.saveAndFlush(any())).thenAnswer(inv -> {
            PlacementStudentDocument d = inv.getArgument(0);
            if (d.getId() == null) d.setId(2L);
            return d;
        });

        PlacementStudentDocument saved = service(false).upload(ME, Type.RESUME, pdf("new"), "../../cv.pdf", null, "me@x");

        assertNotNull(old.getDeletedAt());
        assertFalse(storage.exists(oldKey));
        assertTrue(storage.exists(saved.getStorageKey()));
        assertEquals("cv.pdf", saved.getOriginalFileName());
        assertTrue(saved.getStorageKey().startsWith("students/" + ME + "/resume/"));
        assertEquals(1, filesOnDisk());
    }

    @Test
    void anotherStudentsDocumentIsNotFound() {
        when(repo.findByIdAndRegdnoAndDeletedAtIsNull(7L, ME)).thenReturn(Optional.empty());
        ApiException e = assertThrows(ApiException.class, () -> service(false).get(ME, 7L));
        assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
    }

    @Test
    void resumeDeletionFollowsConfiguredPolicy() {
        PlacementStudentDocument resume = PlacementStudentDocument.builder().id(3L).regdno(ME)
                .documentType("RESUME").storageKey("students/" + ME + "/resume/a.pdf").build();
        when(repo.findByIdAndRegdnoAndDeletedAtIsNull(3L, ME)).thenReturn(Optional.of(resume));

        ApiException e = assertThrows(ApiException.class, () -> service(false).delete(ME, 3L, "me@x"));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatus());
        verify(repo, never()).saveAndFlush(any());

        service(true).delete(ME, 3L, "me@x");
        assertNotNull(resume.getDeletedAt());
    }

    @Test
    void duplicateCertificateIsRejectedBeforeStoring() throws IOException {
        when(repo.countByRegdnoAndDocumentTypeAndDeletedAtIsNull(ME, "CERTIFICATE")).thenReturn(0L);
        when(repo.existsByRegdnoAndDocumentTypeAndChecksumSha256AndDeletedAtIsNull(eq(ME), eq("CERTIFICATE"), anyString()))
                .thenReturn(true);
        ApiException e = assertThrows(ApiException.class,
                () -> service(false).upload(ME, Type.CERTIFICATE, pdf("c"), "aws.pdf", "AWS", "me@x"));
        assertEquals(HttpStatus.CONFLICT, e.getStatus());
        assertEquals(0, filesOnDisk());
    }
}
