package com.aitoubiao.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 招标文件 / 资料文件的文本提取（PDF、Word .docx、TXT/MD/CSV、HTML）。 */
@Service
public class DocParseService {

    public static class UnsupportedFile extends RuntimeException {
        public UnsupportedFile(String message) { super(message); }
    }

    public static class Result {
        public String text = "";
        public int pages = 0;
        public List<List<List<String>>> tables = new ArrayList<>();
        public String warning = "";
    }

    public Result extract(String path, String filename) {
        Path p = Path.of(path);
        String name = (filename == null || filename.isEmpty() ? p.getFileName().toString() : filename).toLowerCase();
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "";
        try {
            if (ext.equals("pdf")) return pdf(p);
            if (ext.equals("docx")) return docx(p);
            if (ext.equals("txt") || ext.equals("md") || ext.equals("csv")) return plain(p);
            if (ext.equals("html") || ext.equals("htm")) {
                Result r = new Result();
                String raw = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                r.text = htmlToText(raw);
                return r;
            }
            if (ext.equals("doc")) throw new UnsupportedFile("暂不支持旧版 .doc，请用 Word/WPS 另存为 .docx 后上传");
            throw new UnsupportedFile("暂不支持 ." + ext + " 文件，请上传 PDF、Word(.docx) 或文本文件");
        } catch (UnsupportedFile e) {
            throw e;
        } catch (Exception e) {
            throw new UnsupportedFile("文件解析失败：" + e.getMessage());
        }
    }

    private Result plain(Path p) throws Exception {
        byte[] raw = Files.readAllBytes(p);
        String text = decodeStrict(raw, StandardCharsets.UTF_8);
        if (text == null) text = decodeStrict(raw, Charset.forName("GB18030"));
        if (text == null) text = new String(raw, StandardCharsets.UTF_8);
        Result r = new Result();
        r.text = normalizeText(text);
        return r;
    }

    private String decodeStrict(byte[] raw, Charset cs) {
        try {
            return cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private Result pdf(Path p) throws Exception {
        Result r = new Result();
        try (PDDocument doc = Loader.loadPDF(new File(p.toString()))) {
            int n = doc.getNumberOfPages();
            List<String> parts = new ArrayList<>();
            int totalChars = 0;
            PDFTextStripper stripper = new PDFTextStripper();
            for (int i = 1; i <= n; i++) {
                stripper.setStartPage(i);
                stripper.setEndPage(i);
                String t;
                try { t = stripper.getText(doc); } catch (Exception e) { t = ""; }
                t = normalizeText(t);
                totalChars += t.length();
                parts.add("【第" + i + "页】\n" + t);
            }
            r.text = String.join("\n\n", parts);
            r.pages = n;
            if (n > 0 && totalChars / (double) n < 40) {
                r.warning = "疑似扫描件（每页可识别文字很少），解析结果会不完整，建议先用 OCR 转成可复制文字的 PDF 再上传";
            }
        }
        return r;
    }

    private static final Pattern HEADING = Pattern.compile("(?i)(?:Heading|标题)\\s*(\\d)");

    private Result docx(Path p) throws Exception {
        Result r = new Result();
        List<String> lines = new ArrayList<>();
        try (XWPFDocument doc = new XWPFDocument(Files.newInputStream(p))) {
            for (IBodyElement el : doc.getBodyElements()) {
                if (el instanceof XWPFParagraph para) {
                    String text = para.getText() == null ? "" : para.getText().strip();
                    if (text.isEmpty()) continue;
                    String style = "";
                    String styleId = para.getStyle();
                    if (styleId != null) {
                        XWPFStyle st = doc.getStyles() == null ? null : doc.getStyles().getStyle(styleId);
                        style = st != null && st.getName() != null ? st.getName() : styleId;
                    }
                    Matcher m = HEADING.matcher(style == null ? "" : style);
                    if (m.find()) lines.add("#".repeat(Integer.parseInt(m.group(1))) + " " + text);
                    else lines.add(text);
                } else if (el instanceof XWPFTable tbl) {
                    List<List<String>> rows = new ArrayList<>();
                    for (XWPFTableRow row : tbl.getRows()) {
                        List<String> cells = new ArrayList<>();
                        Object prev = null;
                        for (XWPFTableCell c : row.getTableCells()) {
                            Object tc = c.getCTTc();
                            if (prev != null && tc == prev) continue;
                            prev = tc;
                            cells.add(c.getText().replaceAll("\\s+", " ").strip());
                        }
                        rows.add(cells);
                    }
                    if (!rows.isEmpty()) {
                        r.tables.add(rows);
                        lines.add("");
                        for (List<String> row : rows) lines.add("| " + String.join(" | ", row) + " |");
                        lines.add("");
                    }
                }
            }
        }
        r.text = normalizeText(String.join("\n", lines));
        return r;
    }

    /** 与原 textutil.html_to_text 相同思路：去脚本样式、表格行转“单元格 | 单元格”、块级标签换行。 */
    public String htmlToText(String html) {
        Document doc = Jsoup.parse(html == null ? "" : html);
        for (Element t : doc.select("script, style, noscript")) t.remove();
        for (Element tr : doc.select("tr")) {
            List<String> cells = new ArrayList<>();
            for (Element c : tr.select("td, th")) {
                String s = c.text().strip();
                if (!s.isEmpty()) cells.add(s);
            }
            tr.replaceWith(new TextNode("\n" + String.join(" | ", cells) + "\n"));
        }
        for (Element br : doc.select("br")) br.replaceWith(new TextNode("\n"));
        for (Element tag : doc.select("p, div, li, tr, h1, h2, h3, h4, h5, h6, table, blockquote, section, article")) {
            tag.before(new TextNode("\n"));
            tag.after(new TextNode("\n"));
        }
        return normalizeText(doc.text().isEmpty() ? doc.wholeText() : doc.text());
    }

    /** 与 Python normalize_text 一致。 */
    public static String normalizeText(String text) {
        if (text == null) text = "";
        text = text.replace("&nbsp;", " ").replace("\u00a0", " ").replace("\u3000", " ").replace("\r", "");
        StringBuilder sb = new StringBuilder();
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].replaceAll("[ \\t]+", " ").strip();
            if (i > 0) sb.append("\n");
            sb.append(line);
        }
        String out = sb.toString().replaceAll("\\n{3,}", "\n\n");
        return out.strip();
    }
}
