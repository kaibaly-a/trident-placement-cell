package com.trident.placement.storage;

import com.trident.placement.exception.ApiException;
import com.trident.placement.storage.UploadValidator.Kind;
import com.trident.placement.storage.UploadValidator.ValidatedFile;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UploadValidatorTest {

    private final UploadValidator validator = new UploadValidator(DataSize.ofKilobytes(64), DataSize.ofKilobytes(64));

    static byte[] pdf(String body) {
        return ("%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n" + body + "\ntrailer << >>\n%%EOF\n")
                .getBytes(StandardCharsets.ISO_8859_1);
    }

    static byte[] image(String format, int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, 0x336699);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }

    private static HttpStatus statusOf(Runnable r) {
        return assertThrows(ApiException.class, r::run).getStatus();
    }

    @Test
    void acceptsRealPdf() {
        byte[] content = pdf("");
        ValidatedFile f = validator.validate(Kind.PDF, content, "My Resume.pdf");
        assertEquals("application/pdf", f.contentType());
        assertEquals("pdf", f.extension());
        assertArrayEquals(content, f.bytes());
        assertEquals(64, f.sha256().length());
    }

    @Test
    void rejectsRenamedFileAsPdf() throws Exception {
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, statusOf(() -> validator.validate(Kind.PDF,
                "MZ this is an exe".getBytes(StandardCharsets.US_ASCII), "resume.pdf")));
        byte[] png = image("png", 10, 10);
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, statusOf(() -> validator.validate(Kind.PDF, png, "resume.pdf")));
    }

    @Test
    void rejectsPdfWithWrongExtensionTruncationOrScripts() {
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, statusOf(() -> validator.validate(Kind.PDF, pdf(""), "resume.exe")));
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, statusOf(() -> validator.validate(Kind.PDF,
                "%PDF-1.4\n1 0 obj".getBytes(StandardCharsets.US_ASCII), "resume.pdf")));
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, statusOf(() -> validator.validate(Kind.PDF,
                pdf("<< /S /JavaScript /JS (app.alert(1)) >>"), "resume.pdf")));
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, statusOf(() -> validator.validate(Kind.PDF,
                pdf("<< /S /Launch /F (cmd.exe) >>"), "resume.pdf")));
    }

    @Test
    void rejectsEmptyAndOversizedFiles() {
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> validator.validate(Kind.PDF, new byte[0], "a.pdf")));
        byte[] big = new byte[65 * 1024];
        System.arraycopy(pdf(""), 0, big, 0, 20);
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, statusOf(() -> validator.validate(Kind.PDF, big, "a.pdf")));
    }

    @Test
    void acceptsPngAndJpegAndReencodesThem() throws Exception {
        ValidatedFile png = validator.validate(Kind.IMAGE, image("png", 40, 30), "me.png");
        assertEquals("image/png", png.contentType());
        assertNotNull(ImageIO.read(new ByteArrayInputStream(png.bytes())));

        ValidatedFile jpg = validator.validate(Kind.IMAGE, image("jpg", 40, 30), "me.JPEG");
        assertEquals("image/jpeg", jpg.contentType());
        assertEquals("jpg", jpg.extension());
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(jpg.bytes()));
        assertEquals(40, decoded.getWidth());
    }

    @Test
    void scalesLargePhotosDown() throws Exception {
        UploadValidator roomy = new UploadValidator(DataSize.ofMegabytes(5), DataSize.ofMegabytes(5));
        ValidatedFile f = roomy.validate(Kind.IMAGE, image("png", 2048, 1024), "big.png");
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(f.bytes()));
        assertEquals(1024, decoded.getWidth());
        assertEquals(512, decoded.getHeight());
    }

    @Test
    void rejectsFakeImagesAndWrongExtensions() throws Exception {
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, statusOf(() -> validator.validate(Kind.IMAGE,
                "<svg onload=alert(1)>".getBytes(StandardCharsets.US_ASCII), "me.png")));
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, statusOf(() -> validator.validate(Kind.IMAGE, pdf(""), "me.jpg")));
        byte[] png = image("png", 10, 10);
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, statusOf(() -> validator.validate(Kind.IMAGE, png, "me.gif")));
        // Valid magic bytes but truncated image data
        byte[] truncated = java.util.Arrays.copyOf(png, 20);
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, statusOf(() -> validator.validate(Kind.IMAGE, truncated, "me.png")));
    }

    @Test
    void displayNameDropsPathsAndUnsafeCharacters() {
        assertEquals("passwd.pdf", UploadValidator.safeDisplayName("../../etc/passwd.pdf"));
        assertEquals("evil.pdf", UploadValidator.safeDisplayName("C:\\Windows\\..\\evil.pdf"));
        assertEquals("a_b_.pdf", UploadValidator.safeDisplayName("a<b>.pdf"));
        assertEquals("file", UploadValidator.safeDisplayName(null));
        assertEquals("htaccess", UploadValidator.safeDisplayName(".htaccess"));
        assertTrue(UploadValidator.safeDisplayName("x".repeat(500) + ".pdf").length() <= 120);
    }
}
