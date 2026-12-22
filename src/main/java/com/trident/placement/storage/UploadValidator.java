package com.trident.placement.storage;

import com.trident.placement.exception.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Locale;

/**
 * Validates uploads by their actual content, not their name or the browser's MIME type.
 *
 *  PDF   must start with "%PDF-", end with "%%EOF", and contain no JavaScript / launch actions.
 *  Photo must be a real PNG or JPEG (magic bytes) that decodes; it is re-encoded, which drops
 *        embedded metadata such as GPS location, and scaled down to at most 1024 px.
 */
@Component
public class UploadValidator {

    public enum Kind { PDF, IMAGE }

    /** Result of a successful validation: the bytes to store and their real type. */
    public record ValidatedFile(byte[] bytes, String contentType, String extension, String sha256, String originalName) {
    }

    private static final byte[] PNG_MAGIC = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final int MAX_IMAGE_SIDE_INPUT = 8000;
    private static final int MAX_IMAGE_SIDE_STORED = 1024;

    private final long maxPdfBytes;
    private final long maxImageBytes;

    public UploadValidator(@Value("${app.documents.max-pdf-size:5MB}") DataSize maxPdf,
                           @Value("${app.documents.max-photo-size:2MB}") DataSize maxImage) {
        this.maxPdfBytes = maxPdf.toBytes();
        this.maxImageBytes = maxImage.toBytes();
    }

    public long maxPdfBytes() {
        return maxPdfBytes;
    }

    public long maxImageBytes() {
        return maxImageBytes;
    }

    public ValidatedFile validate(Kind kind, byte[] content, String originalName) {
        if (content == null || content.length == 0) throw ApiException.badRequest("The file is empty.");
        String name = safeDisplayName(originalName);
        String ext = extensionOf(name);

        if (kind == Kind.PDF) {
            if (content.length > maxPdfBytes) {
                throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PDF files can be at most " + human(maxPdfBytes) + ".");
            }
            if (!"pdf".equals(ext)) throw unsupported("Only PDF files are accepted.");
            checkPdf(content);
            return new ValidatedFile(content, "application/pdf", "pdf", sha256(content), name);
        }

        if (content.length > maxImageBytes) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "Photos can be at most " + human(maxImageBytes) + ".");
        }
        if (!"jpg".equals(ext) && !"jpeg".equals(ext) && !"png".equals(ext)) {
            throw unsupported("Only JPG, JPEG or PNG photos are accepted.");
        }
        boolean png = startsWith(content, PNG_MAGIC);
        boolean jpeg = content.length > 3 && (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8 && (content[2] & 0xFF) == 0xFF;
        if (!png && !jpeg) throw unsupported("This file is not a valid JPG or PNG image.");

        byte[] cleaned = reencode(content, png ? "png" : "jpg");
        return new ValidatedFile(cleaned, png ? "image/png" : "image/jpeg", png ? "png" : "jpg", sha256(cleaned), name);
    }

    // ── PDF ──────────────────────────────────────────────────────────────────

    private static void checkPdf(byte[] content) {
        if (!startsWith(content, "%PDF-".getBytes(StandardCharsets.US_ASCII))) {
            throw unsupported("This file is not a valid PDF.");
        }
        int tailStart = Math.max(0, content.length - 2048);
        String tail = new String(content, tailStart, content.length - tailStart, StandardCharsets.ISO_8859_1);
        if (!tail.contains("%%EOF")) throw unsupported("This PDF looks incomplete or damaged.");

        // Active content is not needed in a resume or certificate and is a common attack vector.
        String body = new String(content, StandardCharsets.ISO_8859_1);
        if (body.contains("/JavaScript") || body.contains("/JS ") || body.contains("/JS(") || body.contains("/Launch")
                || body.contains("/EmbeddedFile")) {
            throw unsupported("PDFs with scripts, launch actions or embedded files are not accepted. "
                    + "Export the document again as a plain PDF.");
        }
    }

    // ── Images ───────────────────────────────────────────────────────────────

    private static byte[] reencode(byte[] content, String format) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(content))) {
            if (in == null) throw unsupported("This image could not be read.");
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw unsupported("This image could not be read.");
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                // Check dimensions before decoding, so a tiny file cannot expand into a huge image.
                if (w <= 0 || h <= 0 || w > MAX_IMAGE_SIDE_INPUT || h > MAX_IMAGE_SIDE_INPUT) {
                    throw unsupported("The image dimensions are not supported.");
                }
                BufferedImage src = reader.read(0);
                BufferedImage out = scale(src, "png".equals(format));
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                if (!ImageIO.write(out, "png".equals(format) ? "png" : "jpg", bos)) {
                    throw unsupported("This image could not be processed.");
                }
                return bos.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw unsupported("This image could not be read.");
        }
    }

    private static BufferedImage scale(BufferedImage src, boolean keepAlpha) {
        int w = src.getWidth();
        int h = src.getHeight();
        double f = Math.min(1.0, (double) MAX_IMAGE_SIDE_STORED / Math.max(w, h));
        int nw = Math.max(1, (int) Math.round(w * f));
        int nh = Math.max(1, (int) Math.round(h * f));
        BufferedImage dst = new BufferedImage(nw, nh, keepAlpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            if (!keepAlpha) {
                g.setColor(java.awt.Color.WHITE);
                g.fillRect(0, 0, nw, nh);
            }
            g.drawImage(src, 0, 0, nw, nh, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** Display-only name: path parts and control / unusual characters removed, length capped. */
    public static String safeDisplayName(String original) {
        String n = original == null ? "" : original;
        n = n.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1);
        n = n.replaceAll("[^A-Za-z0-9 ._()\\-]", "_").trim();
        while (n.startsWith(".")) n = n.substring(1);
        if (n.isBlank()) n = "file";
        return n.length() > 120 ? n.substring(n.length() - 120) : n;
    }

    private static String extensionOf(String name) {
        int i = name.lastIndexOf('.');
        return i < 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean startsWith(byte[] content, byte[] prefix) {
        if (content.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if (content[i] != prefix[i]) return false;
        return true;
    }

    private static ApiException unsupported(String message) {
        return new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, message);
    }

    static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String human(long bytes) {
        return bytes >= 1024 * 1024 ? (bytes / (1024 * 1024)) + " MB" : (bytes / 1024) + " KB";
    }
}
