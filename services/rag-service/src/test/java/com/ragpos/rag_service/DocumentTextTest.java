package com.ragpos.rag_service;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.document.DocumentText;
import com.ragpos.rag_service.application.document.DocumentText.Chunk;
import com.ragpos.rag_service.application.document.DocumentText.FileType;
import com.ragpos.rag_service.application.document.DocumentText.Line;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Text extraction and chunking of uploaded store documents, on files built in memory. */
class DocumentTextTest {

    @Test
    void readsDocxParagraphsAndTables() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("Sự kiện tháng 12");
            doc.createParagraph().createRun().setText("Ngày 24/12: giảm 10% toàn bộ đồ uống mừng Giáng sinh.");
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("Ngày");
            table.getRow(0).getCell(1).setText("Sự kiện");
            table.getRow(1).getCell(0).setText("31/12");
            table.getRow(1).getCell(1).setText("Mở cửa đến 23h");
            doc.write(out);
        }
        List<Line> lines = DocumentText.extract(FileType.DOCX, out.toByteArray());
        assertThat(lines).extracting(Line::text).containsExactly(
                "Sự kiện tháng 12", "Ngày 24/12: giảm 10% toàn bộ đồ uống mừng Giáng sinh.", "Ngày | Sự kiện", "31/12 | Mở cửa đến 23h");
        assertThat(lines).extracting(Line::number).containsExactly(1, 2, 3, 4);

        List<Chunk> chunks = DocumentText.chunk(lines);
        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).location()).isEqualTo("dòng 1–4");
        assertThat(chunks.get(0).content()).contains("Giáng sinh").contains("31/12 | Mở cửa đến 23h");
    }

    @Test
    void labelsSpreadsheetCellsWithTheirHeaderAndKeepsSheetsApart() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            XSSFSheet suppliers = workbook.createSheet("Nhà cung cấp");
            suppliers.createRow(0).createCell(0).setCellValue("Tên");
            suppliers.getRow(0).createCell(1).setCellValue("Điện thoại");
            suppliers.createRow(1).createCell(0).setCellValue("Minh Phát");
            suppliers.getRow(1).createCell(1).setCellValue("0909123456");
            XSSFSheet prices = workbook.createSheet("Giá");
            prices.createRow(0).createCell(0).setCellValue("Sản phẩm");
            prices.getRow(0).createCell(1).setCellValue("Giá");
            prices.createRow(2).createCell(0).setCellValue("Bánh ABC");
            prices.getRow(2).createCell(1).setCellValue(15000);
            workbook.write(out);
        }
        List<Line> lines = DocumentText.extract(FileType.XLSX, out.toByteArray());
        assertThat(lines).extracting(Line::text).containsExactly(
                "Tên | Điện thoại", "Tên: Minh Phát | Điện thoại: 0909123456", "Sản phẩm | Giá", "Sản phẩm: Bánh ABC | Giá: 15000");

        List<Chunk> chunks = DocumentText.chunk(lines);
        assertThat(chunks).extracting(Chunk::location).containsExactly("Sheet Nhà cung cấp, dòng 1–2", "Sheet Giá, dòng 1–3");
    }

    @Test
    void readsPdfPageByPage() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (PDDocument pdf = new PDDocument()) {
            for (String text : List.of("Opening hours 7:00 - 22:00", "Supplier Minh Phat delivers on Monday")) {
                PDPage page = new PDPage();
                pdf.addPage(page);
                try (PDPageContentStream stream = new PDPageContentStream(pdf, page)) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    stream.newLineAtOffset(72, 700);
                    stream.showText(text);
                    stream.endText();
                }
            }
            pdf.save(out);
        }
        List<Chunk> chunks = DocumentText.chunk(DocumentText.extract(FileType.PDF, out.toByteArray()));
        assertThat(chunks).extracting(Chunk::location).containsExactly("trang 1, dòng 1", "trang 2, dòng 1");
        assertThat(chunks.get(1).content()).isEqualTo("Supplier Minh Phat delivers on Monday");
    }

    @Test
    void splitsLongTextIntoBoundedPassagesAndRejectsWhatItCannotRead() {
        String line = "Khuyến mãi cuối năm cho khách hàng thân thiết. ".repeat(10).strip();
        byte[] text = ("\uFEFF" + (line + "\n").repeat(10)).getBytes(StandardCharsets.UTF_8);
        List<Chunk> chunks = DocumentText.chunk(DocumentText.extract(FileType.TXT, text));
        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(chunks).allSatisfy(c -> assertThat(c.content().length()).isLessThanOrEqualTo(500));
        assertThat(chunks.get(0).content()).startsWith("Khuyến mãi");
        assertThat(chunks).extracting(Chunk::position).containsExactly(java.util.stream.IntStream.range(0, chunks.size()).boxed().toArray(Integer[]::new));

        assertThat(DocumentText.typeOf("Su-kien.DOCX")).isEqualTo(FileType.DOCX);
        assertThatThrownBy(() -> DocumentText.typeOf("anh.png")).isInstanceOf(DomainException.class)
                .hasMessageContaining("Chỉ hỗ trợ");
        assertThatThrownBy(() -> DocumentText.extract(FileType.PDF, "not a pdf".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(DomainException.class).hasMessageContaining("Không đọc được");
    }
}
