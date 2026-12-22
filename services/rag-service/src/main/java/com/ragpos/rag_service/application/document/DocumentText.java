package com.ragpos.rag_service.application.document;

import com.ragpos.common.web.DomainException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Plain text of an uploaded store document, line by line, and its split into passages for retrieval.
 * Each line remembers where it came from ("trang 2", "Sheet Nhập kho") so an answer can cite the place.
 */
public final class DocumentText {

    public enum FileType { PDF, DOCX, XLSX, TXT }

    /** section: page or sheet (null for DOCX/TXT); number: line (or spreadsheet row) within the section, from 1. */
    public record Line(String section, int number, String text) {
    }

    public record Chunk(int position, String location, String content) {
    }

    /** About the 128 tokens the embedding model reads; a longer passage would be embedded only in part. */
    static final int CHUNK_CHARS = 500;

    private DocumentText() {
    }

    public static FileType typeOf(String fileName) {
        String name = fileName.toLowerCase(Locale.ROOT);
        if (name.endsWith(".pdf")) return FileType.PDF;
        if (name.endsWith(".docx")) return FileType.DOCX;
        if (name.endsWith(".xlsx")) return FileType.XLSX;
        if (name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".csv")) return FileType.TXT;
        throw DomainException.badRequest("UNSUPPORTED_FILE_TYPE", "Chỉ hỗ trợ tệp PDF, DOCX, XLSX, TXT, MD hoặc CSV.");
    }

    public static List<Line> extract(FileType type, byte[] bytes) {
        try {
            return switch (type) {
                case PDF -> pdf(bytes);
                case DOCX -> docx(bytes);
                case XLSX -> xlsx(bytes);
                case TXT -> text(bytes);
            };
        } catch (IOException | RuntimeException e) {
            if (e instanceof DomainException domain) throw domain;
            throw DomainException.badRequest("UNREADABLE_FILE", "Không đọc được nội dung tệp. Hãy kiểm tra tệp có bị hỏng hoặc đặt mật khẩu.");
        }
    }

    private static List<Line> pdf(byte[] bytes) throws IOException {
        List<Line> lines = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                addLines(lines, "trang " + page, stripper.getText(document));
            }
        }
        return lines;
    }

    private static List<Line> docx(byte[] bytes) throws IOException {
        List<Line> lines = new ArrayList<>();
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            for (IBodyElement element : document.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    addLines(lines, null, paragraph.getText());
                } else if (element instanceof XWPFTable table) {
                    for (XWPFTableRow row : table.getRows()) {
                        List<String> cells = new ArrayList<>();
                        for (XWPFTableCell cell : row.getTableCells()) cells.add(flat(cell.getText()));
                        addLines(lines, null, String.join(" | ", cells));
                    }
                }
            }
        }
        return lines;
    }

    /** Each row becomes "Tiêu đề 1: giá trị | Tiêu đề 2: giá trị" using the sheet's first non-empty row as headers. */
    private static List<Line> xlsx(byte[] bytes) throws IOException {
        List<Line> lines = new ArrayList<>();
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            DataFormatter formatter = new DataFormatter(Locale.of("vi", "VN"));
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            for (Sheet sheet : workbook) {
                List<String> headers = null;
                for (Row row : sheet) {
                    List<String> values = new ArrayList<>();
                    for (int c = 0; c < Math.max(row.getLastCellNum(), 0); c++) {
                        Cell cell = row.getCell(c);
                        values.add(cell == null ? "" : flat(formatter.formatCellValue(cell, evaluator)));
                    }
                    if (values.stream().allMatch(String::isBlank)) continue;
                    if (headers == null) {
                        // Kept as a line too: a sheet without a header row would otherwise lose its first row.
                        headers = values;
                        lines.add(new Line("Sheet " + sheet.getSheetName(), row.getRowNum() + 1, String.join(" | ", values)));
                        continue;
                    }
                    List<String> cells = new ArrayList<>();
                    for (int c = 0; c < values.size(); c++) {
                        if (values.get(c).isBlank()) continue;
                        String header = c < headers.size() ? headers.get(c) : "";
                        cells.add(header.isBlank() ? values.get(c) : header + ": " + values.get(c));
                    }
                    lines.add(new Line("Sheet " + sheet.getSheetName(), row.getRowNum() + 1, String.join(" | ", cells)));
                }
            }
        }
        return lines;
    }

    private static List<Line> text(byte[] bytes) {
        String content = new String(bytes, StandardCharsets.UTF_8);
        if (content.startsWith("\uFEFF")) content = content.substring(1);
        List<Line> lines = new ArrayList<>();
        addLines(lines, null, content);
        return lines;
    }

    private static void addLines(List<Line> lines, String section, String text) {
        if (text == null) return;
        // Sections are contiguous, so numbering continues from the previous line of the same section.
        Line previous = lines.isEmpty() ? null : lines.get(lines.size() - 1);
        int number = previous != null && Objects.equals(previous.section(), section) ? previous.number() : 0;
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (!line.isEmpty()) lines.add(new Line(section, ++number, line));
        }
    }

    private static String flat(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    /**
     * Consecutive lines of one section are packed into passages of at most {@value #CHUNK_CHARS} characters; a passage
     * never spans two pages or sheets, and a longer line is cut.
     */
    public static List<Chunk> chunk(List<Line> lines) {
        List<Chunk> chunks = new ArrayList<>();
        List<Line> buffer = new ArrayList<>();
        for (Line line : lines) {
            if (!buffer.isEmpty() && !Objects.equals(buffer.get(0).section(), line.section())) {
                emit(chunks, buffer);
            }
            for (String piece : pieces(line.text())) {
                if (!buffer.isEmpty() && length(buffer) + piece.length() + 1 > CHUNK_CHARS) {
                    emit(chunks, buffer);
                }
                buffer.add(new Line(line.section(), line.number(), piece));
            }
        }
        emit(chunks, buffer);
        return chunks;
    }

    private static List<String> pieces(String text) {
        List<String> pieces = new ArrayList<>();
        for (int start = 0; start < text.length(); start += CHUNK_CHARS) {
            pieces.add(text.substring(start, Math.min(text.length(), start + CHUNK_CHARS)));
        }
        return pieces;
    }

    private static int length(List<Line> buffer) {
        return buffer.stream().mapToInt(l -> l.text().length() + 1).sum();
    }

    private static void emit(List<Chunk> chunks, List<Line> buffer) {
        if (buffer.isEmpty()) return;
        Line first = buffer.get(0);
        Line last = buffer.get(buffer.size() - 1);
        String lines = first.number() == last.number() ? "dòng " + first.number() : "dòng " + first.number() + "–" + last.number();
        String location = first.section() == null ? lines : first.section() + ", " + lines;
        StringBuilder content = new StringBuilder();
        for (Line line : buffer) content.append(line.text()).append('\n');
        chunks.add(new Chunk(chunks.size(), location, content.toString().strip()));
        buffer.clear();
    }
}
