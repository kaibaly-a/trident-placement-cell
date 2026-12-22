package com.trident.placement.storage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalFileStorageServiceTest {

    @TempDir
    Path tmp;

    private LocalFileStorageService storage;

    @BeforeEach
    void setUp() throws IOException {
        storage = new LocalFileStorageService(tmp.resolve("uploads").toString());
        storage.init();
    }

    @Test
    void storesReadsAndDeletesInsideBaseDir() throws IOException {
        String key = StorageKeys.forStudent("2101289370", "resume", "pdf");
        storage.store(key, new byte[]{1, 2, 3});
        assertTrue(storage.exists(key));
        assertTrue(Files.isRegularFile(tmp.resolve("uploads").resolve(key)));
        try (InputStream in = storage.open(key)) {
            assertArrayEquals(new byte[]{1, 2, 3}, in.readAllBytes());
        }
        storage.delete(key);
        assertFalse(storage.exists(key));
        assertDoesNotThrow(() -> storage.delete(key)); // already gone is fine
    }

    @Test
    void neverOverwritesAnExistingKey() throws IOException {
        String key = StorageKeys.forStudent("2101289370", "profile", "png");
        storage.store(key, new byte[]{1});
        assertThrows(FileAlreadyExistsException.class, () -> storage.store(key, new byte[]{2}));
    }

    @Test
    void rejectsPathTraversalAndUnsafeKeys() throws IOException {
        Files.writeString(tmp.resolve("secret.txt"), "x");
        for (String bad : new String[]{"../secret.txt", "students/../../secret.txt", "/etc/passwd",
                "C:/Windows/win.ini", "students\\..\\..\\secret.txt", "", "students/a b.pdf", "students//x.pdf", ".."}) {
            assertThrows(IllegalArgumentException.class, () -> storage.open(bad), bad);
            assertThrows(IllegalArgumentException.class, () -> storage.store(bad, new byte[]{1}), bad);
            assertFalse(storage.exists(bad), bad);
        }
    }

    @Test
    void generatedKeysAreUniqueAndRejectUnsafeParts() {
        String a = StorageKeys.forStudent("2101289370", "certificates", "pdf");
        String b = StorageKeys.forStudent("2101289370", "certificates", "pdf");
        assertFalse(a.equals(b));
        assertTrue(a.matches("students/2101289370/certificates/[0-9a-f]{32}\\.pdf"));
        assertThrows(IllegalArgumentException.class, () -> StorageKeys.forStudent("../x", "resume", "pdf"));
        assertThrows(IllegalArgumentException.class, () -> StorageKeys.forStudent("2101289370", "../resume", "pdf"));
        assertThrows(IllegalArgumentException.class, () -> StorageKeys.forStudent("2101289370", "resume", "p/df"));
    }

    @Test
    void guardRejectsUnimplementedProvider() {
        assertDoesNotThrow(() -> new StorageProviderGuard("local"));
        assertThrows(IllegalStateException.class, () -> new StorageProviderGuard("azure"));
    }
}
