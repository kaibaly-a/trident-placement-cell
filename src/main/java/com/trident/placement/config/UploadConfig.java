package com.trident.placement.config;

import jakarta.servlet.MultipartConfigElement;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

/**
 * Multipart limits for profile uploads. Uses the standard spring.servlet.multipart.* keys, with
 * defaults just above the largest allowed document (app.documents.max-pdf-size, 5 MB), because
 * Spring's own default of 1 MB would reject normal resumes. The per-type limits are enforced
 * again in UploadValidator.
 */
@Configuration
public class UploadConfig {

    @Bean
    public MultipartConfigElement multipartConfigElement(
            @Value("${spring.servlet.multipart.max-file-size:6MB}") DataSize maxFile,
            @Value("${spring.servlet.multipart.max-request-size:7MB}") DataSize maxRequest) {
        // fileSizeThreshold 0 with an empty location: the container's private temp directory is used.
        return new MultipartConfigElement("", maxFile.toBytes(), maxRequest.toBytes(), 0);
    }
}
