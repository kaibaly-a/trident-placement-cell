package com.trident.placement.storage;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;

/**
 * Development / testing storage on the local disk ({@code app.storage.provider=local}).
 *
 * The base directory ({@code app.storage.local.base-dir}) is private: it is not registered as a
 * static resource location, so files are only reachable through the authenticated download API.
 * Every key is resolved inside the base directory; anything that would escape it is refused.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "app.storage.provider", havingValue = "local", matchIfMissing = true)
public class LocalFileStorageService implements FileStorageService {

    /** Relative, forward-slash keys made of safe segments only. */
    private static final Pattern SAFE_KEY = Pattern.compile("[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*(\\.[a-z0-9]{1,5})?");

    private final Path baseDir;

    public LocalFileStorageService(@Value("${app.storage.local.base-dir:./uploads}") String baseDir) {
        this.baseDir = Paths.get(baseDir).toAbsolutePath().normalize();
    }

    @PostConstruct
    void init() throws IOException {
        Files.createDirectories(baseDir);
        log.info("Local file storage ready at {}", baseDir);
    }

    @Override
    public String providerName() {
        return "local";
    }

    @Override
    public void store(String key, byte[] content) throws IOException {
        Path target = resolve(key);
        Files.createDirectories(target.getParent());
        if (Files.exists(target)) throw new FileAlreadyExistsException("Storage key already in use");

        // Write to a temporary file in the same folder, then move: a crash never leaves a half-written file.
        Path tmp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
        try {
            Files.write(tmp, content);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Override
    public InputStream open(String key) throws IOException {
        return Files.newInputStream(resolve(key));
    }

    @Override
    public void delete(String key) throws IOException {
        Files.deleteIfExists(resolve(key));
    }

    @Override
    public boolean exists(String key) {
        try {
            return Files.isRegularFile(resolve(key));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Resolves a key strictly inside the base directory. */
    Path resolve(String key) {
        if (key == null || key.isBlank() || key.length() > 500 || !SAFE_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("Invalid storage key");
        }
        Path p = baseDir.resolve(key).normalize();
        if (!p.startsWith(baseDir) || p.equals(baseDir)) {
            throw new IllegalArgumentException("Invalid storage key");
        }
        return p;
    }

    Path baseDir() {
        return baseDir;
    }
}
