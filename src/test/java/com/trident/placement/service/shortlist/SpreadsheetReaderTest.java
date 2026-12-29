package com.trident.placement.service.shortlist;

import com.trident.placement.exception.ApiException;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpreadsheetReaderTest {

    private final SpreadsheetReader reader = new SpreadsheetReader(DataSize.ofMegabytes(1));

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void readsExcelNumbersInFullAndFindsTheHeadingBelowATitle() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("Notes");
            var s = wb.createSheet("Aptitude");
            s.createRow(0).createCell(0).setCellValue("Example Company 2026");
            var head = s.createRow(2);
            head.createCell(0).setCellValue("Reg. No.");
            head.createCell(1).setCellValue("Status");
            var row = s.createRow(3);
            row.createCell(0).setCellValue(220128910234d); // a number cell, as companies usually send it
            row.createCell(1).setCellFormula("IF(1=1,\"Pass\",\"Fail\")");
            wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
            wb.write(out);
            var d = reader.read(out.toByteArray(), null);
            assertEquals("Aptitude", d.getSheet());
            assertEquals(List.of("Notes", "Aptitude"), d.getSheetNames());
            assertEquals(1, d.getHeaderRow());
            assertEquals(List.of("220128910234", "Pass"), d.getRows().get(2));
            assertEquals(List.of(1, 3, 4), d.getRowNumbers());
        }
    }

    @Test
    void readsCsvVariants() {
        var d = reader.read(utf8("\uFEFFRoll No;Result\r\n\"2201\";\"Pass; \"\"good\"\"\"\r\n\r\n2202;Fail"), null);
        assertEquals(0, d.getHeaderRow());
        assertEquals(List.of(List.of("Roll No", "Result"), List.of("2201", "Pass; \"good\""), List.of("2202", "Fail")), d.getRows());
        assertEquals(List.of(1, 2, 4), d.getRowNumbers());
        // One column without a heading, and Excel's Windows encoding
        assertEquals(-1, reader.read(utf8("2201\n2202\n"), null).getHeaderRow());
        assertEquals("José", reader.read("2201,José".getBytes(Charset.forName("windows-1252")), null).getRows().get(0).get(1));
    }

    @Test
    void refusesOtherFiles() {
        for (byte[] bad : List.of(new byte[0], utf8("%PDF-1.7 x"), new byte[]{1, 0, 2}, new byte[]{0x50, 0x4B, 3, 4, 9},
                new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11}, new byte[2 * 1024 * 1024], utf8("\n \n"), utf8("1\n".repeat(6000)))) {
            assertThrows(ApiException.class, () -> reader.read(bad, null));
        }
    }
}
