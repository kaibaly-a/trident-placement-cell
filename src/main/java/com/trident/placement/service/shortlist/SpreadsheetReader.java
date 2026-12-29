package com.trident.placement.service.shortlist;

import com.trident.placement.dto.admin.RoundImportDtos.SheetData;
import com.trident.placement.exception.ApiException;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Reads the cells of a CSV or XLSX file as text. The type is decided by the content, not the name.
 * The file is read in memory and never stored; macros and formulas are not run (a formula gives its last saved value).
 */
@Component
public class SpreadsheetReader {

    public static final int MAX_ROWS = 5000;
    static final int MAX_COLUMNS = 60;
    private static final int MAX_CELL = 1000;
    private static final int HEADER_SEARCH = 20;
    private static final Pattern ID_HEADING = Pattern.compile("(?i).*(regd|reg\\b|reg\\.|regis|roll|enrol|e-?mail).*");

    private final long maxBytes;

    public SpreadsheetReader(@Value("${app.shortlist.max-import-size:2MB}") DataSize max) {
        this.maxBytes = max.toBytes();
    }

    public SheetData read(byte[] content, String sheetName) {
        if (content == null || content.length == 0) throw ApiException.badRequest("The file is empty.");
        if (content.length > maxBytes) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "The file can be at most " + (maxBytes / 1024) + " KB.");
        }
        SheetData data;
        if (startsWith(content, 0x50, 0x4B)) data = xlsx(content, sheetName);
        else if (startsWith(content, 0xD0, 0xCF)) {
            throw unsupported("Old .xls and password-protected files cannot be read. Save it as a normal .xlsx or CSV file.");
        } else data = csv(content);

        if (data.getRows().isEmpty()) throw ApiException.badRequest("No rows were found in this file.");
        data.setHeaderRow(headerRow(data.getRows()));
        return data;
    }

    // ── XLSX ─────────────────────────────────────────────────────────────────

    private static SheetData xlsx(byte[] content, String wanted) {
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(content))) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < wb.getNumberOfSheets(); i++) {
                if (wb.getSheetVisibility(i) == SheetVisibility.VISIBLE) names.add(wb.getSheetName(i));
            }
            Sheet sheet = null;
            if (wanted != null && names.contains(wanted)) sheet = wb.getSheet(wanted);
            for (int i = 0; sheet == null && i < names.size(); i++) {
                Sheet s = wb.getSheet(names.get(i));
                if (s.getPhysicalNumberOfRows() > 0) sheet = s;
            }
            if (sheet == null) throw ApiException.badRequest("No rows were found in this file.");

            DataFormatter format = new DataFormatter(Locale.ENGLISH);
            format.setUseCachedValuesForFormulaCells(true);
            List<List<String>> rows = new ArrayList<>();
            List<Integer> numbers = new ArrayList<>();
            for (Row r : sheet) {
                List<String> cells = new ArrayList<>();
                int last = Math.min(r.getLastCellNum(), MAX_COLUMNS);
                for (int c = 0; c < last; c++) cells.add(clean(text(r.getCell(c), format)));
                add(rows, numbers, cells, r.getRowNum() + 1);
            }
            return SheetData.builder().sheetNames(names).sheet(sheet.getSheetName()).rows(rows).rowNumbers(numbers).build();
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) { // POI reports damaged or oversized files with many different exceptions
            throw unsupported("This file could not be read as an Excel workbook. Save it again as .xlsx or CSV.");
        }
    }

    /** Whole numbers in full: Excel would display a long registration number as 2.20129E+11. */
    private static String text(Cell cell, DataFormatter format) {
        if (cell == null) return "";
        CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        if (type == CellType.ERROR) return "";
        if (type == CellType.NUMERIC && !DateUtil.isCellDateFormatted(cell)) {
            double d = cell.getNumericCellValue();
            if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
        }
        return format.formatCellValue(cell);
    }

    // ── CSV ──────────────────────────────────────────────────────────────────

    private static SheetData csv(byte[] content) {
        for (byte b : content) {
            if (b == 0) throw unsupported("Only CSV and XLSX files can be read.");
        }
        if (startsWith(content, '%', 'P', 'D', 'F')) throw unsupported("Only CSV and XLSX files can be read.");
        String text = decode(content);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        char separator = separator(text);

        List<List<String>> rows = new ArrayList<>();
        List<Integer> numbers = new ArrayList<>();
        int number = 1;
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch != '"') cell.append(ch);
                else if (i + 1 < text.length() && text.charAt(i + 1) == '"') cell.append(text.charAt(i++));
                else quoted = false;
            } else if (ch == '"' && cell.toString().isBlank()) {
                cell.setLength(0);
                quoted = true;
            } else if (ch == separator) {
                endCell(row, cell);
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                endCell(row, cell);
                add(rows, numbers, row, number++);
                row = new ArrayList<>();
            } else {
                cell.append(ch);
            }
        }
        endCell(row, cell);
        add(rows, numbers, row, number);
        return SheetData.builder().sheetNames(List.of()).rows(rows).rowNumbers(numbers).build();
    }

    private static void endCell(List<String> row, StringBuilder cell) {
        if (row.size() < MAX_COLUMNS) row.add(clean(cell.toString()));
        cell.setLength(0);
    }

    private static String decode(byte[] content) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException e) {
            return new String(content, Charset.forName("windows-1252")); // Excel's usual "CSV" on Windows
        }
    }

    /** The most frequent of comma, semicolon and tab in the first lines. */
    private static char separator(String text) {
        String head = text.substring(0, Math.min(text.length(), 4000));
        char best = ',';
        long most = 0;
        for (char c : new char[]{',', ';', '\t'}) {
            long n = head.chars().filter(x -> x == c).count();
            if (n > most) {
                most = n;
                best = c;
            }
        }
        return best;
    }

    // ── shared ───────────────────────────────────────────────────────────────

    /** Blank rows are dropped. */
    private static void add(List<List<String>> rows, List<Integer> numbers, List<String> cells, int number) {
        if (cells.stream().allMatch(String::isEmpty)) return;
        if (rows.size() >= MAX_ROWS + HEADER_SEARCH) {
            throw ApiException.badRequest("The file has more than " + MAX_ROWS + " rows. Split it into smaller files.");
        }
        rows.add(cells);
        numbers.add(number);
    }

    private static int headerRow(List<List<String>> rows) {
        for (int i = 0; i < Math.min(rows.size(), HEADER_SEARCH); i++) {
            // A heading is text without digits; that keeps "reg-2201..." or an email address from counting.
            if (rows.get(i).stream().anyMatch(c -> c.length() <= 60 && !c.matches(".*[0-9@].*") && ID_HEADING.matcher(c).matches())
                    && rows.get(i).stream().filter(c -> !c.isEmpty()).count() >= Math.min(2, width(rows))) return i;
        }
        return -1;
    }

    private static long width(List<List<String>> rows) {
        return rows.stream().mapToLong(r -> r.stream().filter(c -> !c.isEmpty()).count()).max().orElse(0);
    }

    private static String clean(String s) {
        String v = s == null ? "" : s.replace('\u00A0', ' ').trim();
        return v.length() > MAX_CELL ? v.substring(0, MAX_CELL) : v;
    }

    private static boolean startsWith(byte[] content, int... prefix) {
        if (content.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if ((content[i] & 0xFF) != prefix[i]) return false;
        return true;
    }

    private static ApiException unsupported(String message) {
        return new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, message);
    }
}
