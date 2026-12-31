package com.trident.placement.service;

import com.trident.placement.dto.tpo.StudentMgmtDtos.Row;
import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Hyperlink;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Excel list of students in the format sent to companies. */
final class StudentWorkbook {

    /** What a student added to their profile. {@code resumeFile} is the path next to the Excel file, or null. */
    record Extra(String skills, String linkedin, String github, String resumeFile) {
        static final Extra NONE = new Extra(null, null, null, null);
    }

    private static final String EMPTY = "\u2014";

    private final CellStyle text;
    private final CellStyle decimal;
    private final CellStyle link;
    private final CreationHelper helper;

    private StudentWorkbook(SXSSFWorkbook wb) {
        helper = wb.getCreationHelper();
        text = wb.createCellStyle();
        text.setDataFormat(wb.createDataFormat().getFormat("@"));
        decimal = wb.createCellStyle();
        decimal.setDataFormat(wb.createDataFormat().getFormat("0.00"));
        Font blue = wb.createFont();
        blue.setUnderline(Font.U_SINGLE);
        blue.setColor(IndexedColors.BLUE.getIndex());
        link = wb.createCellStyle();
        link.setFont(blue);
    }

    /** @param extras by registration number; null leaves the profile and resume columns out */
    static byte[] write(List<Row> rows, Map<String, Extra> extras) {
        List<String> header = new ArrayList<>(List.of("Student Name", "Email", "Phone Number", "Roll Number", "Branch",
                "Passout Year", "10th %", "12th %", "CGPA", "Placement Status"));
        List<Integer> widths = new ArrayList<>(List.of(28, 34, 16, 16, 10, 12, 9, 9, 8, 16));
        if (extras != null) {
            header.addAll(List.of("Skills", "LinkedIn", "GitHub", "Resume"));
            widths.addAll(List.of(40, 34, 34, 16));
        }
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            StudentWorkbook w = new StudentWorkbook(wb);
            Sheet sheet = wb.createSheet("Students");
            Font bold = wb.createFont();
            bold.setBold(true);
            CellStyle headStyle = wb.createCellStyle();
            headStyle.setFont(bold);
            org.apache.poi.ss.usermodel.Row head = sheet.createRow(0);
            for (int i = 0; i < header.size(); i++) {
                Cell c = head.createCell(i);
                c.setCellValue(header.get(i));
                c.setCellStyle(headStyle);
                sheet.setColumnWidth(i, widths.get(i) * 256);
            }
            sheet.createFreezePane(0, 1);

            int n = 1;
            for (Row row : rows) {
                org.apache.poi.ss.usermodel.Row x = sheet.createRow(n++);
                w.text(x, 0, row.getName());
                w.text(x, 1, row.getEmail());
                w.text(x, 2, row.getPhone());   // text: keeps leading zeros / no scientific notation
                w.text(x, 3, row.getRegdno());
                w.text(x, 4, row.getBranch());
                if (row.getPassoutYear() != null) x.createCell(5).setCellValue(row.getPassoutYear());
                w.number(x, 6, row.getTenthPercentage());
                w.number(x, 7, row.getTwelfthPercentage());
                w.number(x, 8, row.getCgpa());
                w.text(x, 9, placementLabel(row.getPlacementStatus()));
                if (extras != null) {
                    Extra e = extras.getOrDefault(row.getRegdno(), Extra.NONE);
                    w.text(x, 10, e.skills());
                    w.link(x, 11, HyperlinkType.URL, e.linkedin(), e.linkedin());
                    w.link(x, 12, HyperlinkType.URL, e.github(), e.github());
                    if (e.resumeFile() == null) w.text(x, 13, "Not uploaded");
                    else w.link(x, 13, HyperlinkType.FILE, e.resumeFile(), "View resume");
                }
            }
            wb.write(out);
            wb.dispose();
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Could not build the Excel file", e);
        }
    }

    private void text(org.apache.poi.ss.usermodel.Row x, int col, String v) {
        Cell c = x.createCell(col);
        c.setCellStyle(text);
        c.setCellValue(v == null || v.isBlank() ? EMPTY : v.trim());
    }

    private void number(org.apache.poi.ss.usermodel.Row x, int col, Double v) {
        Cell c = x.createCell(col);
        if (v == null) {
            c.setCellValue(EMPTY);
        } else {
            c.setCellValue(v);
            c.setCellStyle(decimal);
        }
    }

    private void link(org.apache.poi.ss.usermodel.Row x, int col, HyperlinkType type, String address, String label) {
        text(x, col, label);
        if (address == null || address.isBlank()) return;
        Hyperlink h = helper.createHyperlink(type);
        try {
            h.setAddress(address);
        } catch (IllegalArgumentException e) {
            return; // not a usable address: it stays as text
        }
        x.getCell(col).setHyperlink(h);
        x.getCell(col).setCellStyle(link);
    }

    private static String placementLabel(String status) {
        if (status == null) return null;
        return switch (status) {
            case "PLACED" -> "Placed";
            case "IN_PROCESS" -> "In process";
            case "NOT_SELECTED" -> "Not selected";
            case "NOT_APPLIED" -> "Not applied";
            default -> status;
        };
    }
}
