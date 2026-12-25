package com.aitoubiao.service;

import com.aitoubiao.common.Db;
import com.aitoubiao.common.Payload;
import com.aitoubiao.common.Time;
import com.aitoubiao.config.AppProperties;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.BreakType;
import org.apache.poi.xwpf.usermodel.Document;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.TableRowAlign;
import org.apache.poi.xwpf.usermodel.XWPFAbstractNum;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFHeaderFooter;
import org.apache.poi.xwpf.usermodel.XWPFNumbering;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFStyles;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.xmlbeans.impl.xb.xmlschema.SpaceAttribute;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTAbstractNum;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTBorder;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTFldChar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTFonts;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTInd;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTLvl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTNumPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPrGeneral;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSpacing;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblBorders;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STJc;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STLineSpacingRule;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STNumberFormat;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STStyleType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageSz;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTR;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyle;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTbl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblGrid;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblLayoutType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblWidth;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTc;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTText;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STFldCharType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 导出 Word：投标文件 / 投标准备清单。对应 Python 项目 app/exporter.py。
 * - 封面、目录（TOC 域）、页眉项目名称、页脚页码；
 * - 正文宋体小四、标题黑体，1.5 倍行距；表格带边框；证书图片自动插入；
 * - 文件属性写入本投标人自己的信息，不残留模板或他人属性。
 */
@Service
public class ExporterService {
    private static final String BODY_FONT = "宋体";
    private static final String HEAD_FONT = "黑体";

    private static final Pattern INLINE_SPLIT = Pattern.compile("(\\*\\*[^*]+\\*\\*|【待补充[^】]*】)");
    private static final Pattern HEADING_RE = Pattern.compile("^(#{1,4})\\s+(.*)$", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern IMAGE_RE = Pattern.compile("^!\\[([^\\]]*)\\]\\(file:(\\d+)\\)$");
    private static final Pattern CELL_SEP_RE = Pattern.compile(":?-{2,}:?");
    private static final Pattern NO_INDENT_RE = Pattern.compile(
            "^(\\d+[\\.．、]|[（(]\\d+[)）]|致：|投标人|法定代表人|日期|委托|代理人|企业名称|项目名称|投标总价)",
            Pattern.UNICODE_CHARACTER_CLASS);

    private final Db db;
    private final WriterService writer;
    private final AppProperties props;
    private final StorageService storage;

    public ExporterService(Db db, WriterService writer, AppProperties props, StorageService storage) {
        this.db = db;
        this.writer = writer;
        this.props = props;
        this.storage = storage;
    }

    public Path exportBidDoc(long docId, boolean includeUnfinished) {
        try (XWPFDocument d = new XWPFDocument()) {
            Map<String, Object> doc = writer.docFull(docId);
            long projectId = asLong(doc.get("project_id"));
            Map<String, Object> ctx = writer.projectContext(projectId);
            Map<String, Object> p = asMap(ctx.get("project"));
            Map<String, Object> comp = asMap(ctx.get("company"));
            styleDoc(d);
            String compName = str(comp.get("name"));
            String projectName = str(p.get("name"));
            String projectNo = str(p.get("project_no"));
            var cp = d.getProperties().getCoreProperties();
            cp.setCreator(compName);
            cp.setLastModifiedByUser(compName);
            cp.setTitle(projectName + " 投标文件");
            cp.setSubjectProperty(projectNo);
            cp.setDescription("");
            cp.setKeywords("");
            cp.setCategory("");

            // 封面
            for (int i = 0; i < 5; i++) d.createParagraph();
            XWPFParagraph t1 = d.createParagraph();
            t1.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun r1 = t1.createRun();
            setRunText(r1, projectName.isEmpty() ? "项目名称" : projectName);
            setFont(r1, HEAD_FONT, 22.0, Boolean.TRUE, null);
            if (!projectNo.isEmpty()) {
                XWPFParagraph t2 = d.createParagraph();
                t2.setAlignment(ParagraphAlignment.CENTER);
                XWPFRun r2 = t2.createRun();
                setRunText(r2, "项目编号：" + projectNo);
                setFont(r2, BODY_FONT, 14.0, null, null);
            }
            d.createParagraph();
            XWPFParagraph t3 = d.createParagraph();
            t3.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun r3 = t3.createRun();
            setRunText(r3, "投 标 文 件");
            setFont(r3, HEAD_FONT, 36.0, Boolean.TRUE, null);
            for (int i = 0; i < 6; i++) d.createParagraph();
            String[][] coverInfo = {
                    {"投标人", compName + "（盖章）"},
                    {"法定代表人或授权代表", "（签字）"},
                    {"日期", "      年    月    日"}
            };
            for (String[] pair : coverInfo) {
                XWPFParagraph pp = d.createParagraph();
                pp.setAlignment(ParagraphAlignment.CENTER);
                XWPFRun rr = pp.createRun();
                setRunText(rr, pair[0] + "：" + pair[1]);
                setFont(rr, BODY_FONT, 14.0, null, null);
            }
            buildHeaderFooter(d, projectName + " · 投标文件");

            // 目录（分页）
            XWPFParagraph pageBreak = d.createParagraph();
            pageBreak.createRun().addBreak(BreakType.PAGE);
            XWPFParagraph tocTitle = d.createParagraph();
            tocTitle.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun tr = tocTitle.createRun();
            setRunText(tr, "目  录");
            setFont(tr, HEAD_FONT, 16.0, Boolean.TRUE, null);
            XWPFParagraph tocP = d.createParagraph();
            fieldRun(tocP, "TOC \\o \"1-2\" \\h \\z \\u", "（在 Word 中右键此处选择「更新域」生成目录和页码）");

            // 正文
            List<Map<String, Object>> secs = asMapList(doc.get("sections"));
            for (Map<String, Object> s : secs) {
                int level = (int) asLong(s.get("level"));
                if (level == 1) {
                    XWPFParagraph pb = d.createParagraph();
                    pb.createRun().addBreak(BreakType.PAGE);
                }
                addHeading(d, str(s.get("title")), Math.min(3, level));
                renderMarkdownLite(d, str(s.get("content")), level);
            }
            String safe = cpPrefix(sanitizeFilename(projectName.isEmpty() ? "投标文件" : projectName), 60);
            String ts = Time.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
            return saveDoc(d, safe + "_投标文件_" + ts + ".docx");
        } catch (Exception e) {
            throw new IllegalStateException("导出投标文件失败：" + e.getMessage(), e);
        }
    }

    public Path exportChecklist(long projectId, List<Map<String, Object>> checklist, Map<String, Object> keyInfo) {
        try (XWPFDocument d = new XWPFDocument()) {
            Map<String, Object> ctx = writer.projectContext(projectId);
            Map<String, Object> p = asMap(ctx.get("project"));
            Map<String, Object> comp = asMap(ctx.get("company"));
            Map<String, Object> ki = keyInfo == null ? Map.of() : keyInfo;
            styleDoc(d);
            String compName = str(comp.get("name"));
            String projectName = str(p.get("name"));
            var cp = d.getProperties().getCoreProperties();
            cp.setCreator(compName);
            cp.setTitle(projectName + " 投标准备清单");

            addHeading(d, projectName + " — 投标准备与投递清单", 1);
            List<List<String>> info = new ArrayList<>();
            info.add(List.of("投标主体", compName));
            info.add(List.of("项目编号", str(p.get("project_no"))));
            info.add(List.of("采购人", str(p.get("purchaser"))));
            info.add(List.of("投标截止", orStr(p.get("deadline"), ki, "deadline")));
            info.add(List.of("开标时间", orStr(p.get("open_time"), ki, "open_time")));
            String bond = "";
            Object bondRaw = ki.get("bond");
            if (Payload.truthy(bondRaw)) {
                bond = str(bondRaw);
            } else {
                Object bondAmountRaw = p.get("bond_amount");
                if (Payload.truthy(bondAmountRaw)) {
                    bond = String.format(Locale.US, "%,.2f 元", asDouble(bondAmountRaw));
                }
            }
            info.add(List.of("保证金", bond));
            info.add(List.of("投递平台", orStr(p.get("platform_name"), ki, "platform")));
            info.add(List.of("CA 证书持有人", str(p.get("ca_holder"))));
            List<List<String>> infoRows = new ArrayList<>();
            infoRows.add(List.of("项目", "内容"));
            infoRows.addAll(info);
            addTable(d, infoRows);

            addHeading(d, "一、材料清单", 2);
            List<List<String>> rows = new ArrayList<>();
            rows.add(List.of("□", "类别", "要求", "状态", "对应资料", "备注"));
            if (checklist != null) {
                for (Map<String, Object> it : checklist) {
                    if (it == null) continue;
                    String itemsJoined = "";
                    Object itemsObj = it.get("items");
                    if (itemsObj instanceof List<?> itemList) {
                        List<String> names = new ArrayList<>();
                        for (Object o : itemList) names.add(str(asMap(o).get("name")));
                        itemsJoined = cpPrefix(String.join("、", names), 120);
                    }
                    rows.add(List.of(
                            "□",
                            str(it.get("group")),
                            cpPrefix(str(it.get("requirement")), 120),
                            str(it.get("status")),
                            itemsJoined,
                            str(it.get("note"))
                    ));
                }
            }
            addTable(d, rows);

            addHeading(d, "二、投递前确认", 2);
            String[] confirmations = {
                    "标书已通过系统「合规体检」，必须修改项为 0",
                    "报价表合计、投标函金额、大写金额三者一致，且不超过最高限价",
                    "所有需签字盖章的位置已签字盖章（电子投标已用 CA 电子签章）",
                    "投标文件已按平台要求生成加密文件并成功上传，已截图保存回执",
                    "投标保证金已按要求缴纳（如需），并保存缴纳凭证",
                    "纸质投标：正副本份数、密封、标记符合要求"
            };
            for (String c : confirmations) {
                XWPFParagraph pp = d.createParagraph();
                addInline(pp, "□ " + c, null);
            }
            String baseName = projectName.isEmpty() ? "项目" : projectName;
            String safe = cpPrefix(sanitizeFilename(baseName), 60);
            String ts = Time.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
            return saveDoc(d, safe + "_投标清单_" + ts + ".docx");
        } catch (Exception e) {
            throw new IllegalStateException("导出投标清单失败：" + e.getMessage(), e);
        }
    }

    private void styleDoc(XWPFDocument d) throws Exception {
        XWPFNumbering numbering = d.createNumbering();
        CTAbstractNum abstractNum = CTAbstractNum.Factory.newInstance();
        abstractNum.setAbstractNumId(BigInteger.ZERO);
        CTLvl bulletLvl = abstractNum.addNewLvl();
        bulletLvl.setIlvl(BigInteger.ZERO);
        bulletLvl.addNewStart().setVal(BigInteger.ONE);
        bulletLvl.addNewNumFmt().setVal(STNumberFormat.BULLET);
        bulletLvl.addNewLvlText().setVal("•");
        bulletLvl.addNewLvlJc().setVal(STJc.LEFT);
        CTInd lvlInd = bulletLvl.addNewPPr().addNewInd();
        lvlInd.setLeft(BigInteger.valueOf(720));
        lvlInd.setHanging(BigInteger.valueOf(360));
        setRFonts(bulletLvl.addNewRPr(), BODY_FONT);
        BigInteger abstractId = numbering.addAbstractNum(new XWPFAbstractNum(abstractNum));
        BigInteger numId = numbering.addNum(abstractId);

        XWPFStyles styles = d.createStyles();
        styles.addStyle(normalStyle());
        for (int lvl = 1; lvl <= 4; lvl++) {
            int halfPoints = switch (lvl) {
                case 1 -> 32;
                case 2 -> 28;
                case 3 -> 26;
                default -> 24;
            };
            styles.addStyle(headingStyle(lvl, halfPoints));
        }
        styles.addStyle(titleStyle());
        styles.addStyle(listBulletStyle(numId));
        styles.addStyle(tableGridStyle());
        styles.addStyle(headerFooterStyle("Header", "header"));
        styles.addStyle(headerFooterStyle("Footer", "footer"));

        CTSectPr sp = d.getDocument().getBody().getSectPr();
        if (sp == null) sp = d.getDocument().getBody().addNewSectPr();
        CTPageSz size = sp.isSetPgSz() ? sp.getPgSz() : sp.addNewPgSz();
        size.setW(BigInteger.valueOf(11906));
        size.setH(BigInteger.valueOf(16838));
        CTPageMar mar = sp.isSetPgMar() ? sp.getPgMar() : sp.addNewPgMar();
        mar.setTop(BigInteger.valueOf(1417));
        mar.setBottom(BigInteger.valueOf(1417));
        mar.setLeft(BigInteger.valueOf(1417));
        mar.setRight(BigInteger.valueOf(1417));
    }

    // 样式通过 XMLBeans 程序化构建：直接 Factory.parse 原始 XML 会得到文档节点包装，
    // 导致 styles.xml / numbering.xml 中出现嵌套的 <w:style><w:style> 和空编号引用。
    private static CTStyle baseStyle(String styleId, STStyleType.Enum type) {
        CTStyle st = CTStyle.Factory.newInstance();
        st.setStyleId(styleId);
        st.setType(type);
        return st;
    }

    private static void setRFonts(CTRPr rPr, String font) {
        CTFonts fonts = rPr.addNewRFonts();
        fonts.setAscii(font);
        fonts.setHAnsi(font);
        fonts.setEastAsia(font);
    }

    private static void setSize(CTRPr rPr, int halfPoints) {
        rPr.addNewSz().setVal(BigInteger.valueOf(halfPoints));
        rPr.addNewSzCs().setVal(BigInteger.valueOf(halfPoints));
    }

    private static XWPFStyle normalStyle() {
        CTStyle st = baseStyle("Normal", STStyleType.PARAGRAPH);
        st.setDefault("1");
        st.addNewName().setVal("Normal");
        st.addNewQFormat();
        CTPPrGeneral pPr = st.addNewPPr();
        CTSpacing spacing = pPr.addNewSpacing();
        spacing.setAfter(BigInteger.ZERO);
        spacing.setLine(BigInteger.valueOf(360));
        spacing.setLineRule(STLineSpacingRule.AUTO);
        CTRPr rPr = st.addNewRPr();
        setRFonts(rPr, BODY_FONT);
        setSize(rPr, 24);
        return new XWPFStyle(st);
    }

    private static XWPFStyle headingStyle(int level, int halfPoints) {
        CTStyle st = baseStyle("Heading" + level, STStyleType.PARAGRAPH);
        st.addNewName().setVal("heading " + level);
        st.addNewBasedOn().setVal("Normal");
        st.addNewNext().setVal("Normal");
        st.addNewQFormat();
        CTPPrGeneral pPr = st.addNewPPr();
        pPr.addNewKeepNext();
        pPr.addNewKeepLines();
        CTSpacing spacing = pPr.addNewSpacing();
        spacing.setBefore(BigInteger.valueOf(240));
        spacing.setAfter(BigInteger.valueOf(120));
        pPr.addNewOutlineLvl().setVal(BigInteger.valueOf(level - 1));
        CTRPr rPr = st.addNewRPr();
        setRFonts(rPr, HEAD_FONT);
        rPr.addNewB();
        rPr.addNewBCs();
        rPr.addNewColor().setVal("000000");
        setSize(rPr, halfPoints);
        return new XWPFStyle(st);
    }

    private static XWPFStyle titleStyle() {
        CTStyle st = baseStyle("Title", STStyleType.PARAGRAPH);
        st.addNewName().setVal("Title");
        st.addNewBasedOn().setVal("Normal");
        st.addNewNext().setVal("Normal");
        st.addNewQFormat();
        CTPPrGeneral pPr = st.addNewPPr();
        CTSpacing spacing = pPr.addNewSpacing();
        spacing.setBefore(BigInteger.valueOf(240));
        spacing.setAfter(BigInteger.valueOf(60));
        CTRPr rPr = st.addNewRPr();
        setRFonts(rPr, HEAD_FONT);
        rPr.addNewB();
        rPr.addNewBCs();
        rPr.addNewColor().setVal("000000");
        setSize(rPr, 56);
        return new XWPFStyle(st);
    }

    private static XWPFStyle listBulletStyle(BigInteger numId) {
        CTStyle st = baseStyle("ListBullet", STStyleType.PARAGRAPH);
        st.addNewName().setVal("List Bullet");
        st.addNewBasedOn().setVal("Normal");
        st.addNewNext().setVal("ListBullet");
        st.addNewQFormat();
        CTPPrGeneral pPr = st.addNewPPr();
        CTNumPr numPr = pPr.addNewNumPr();
        numPr.addNewIlvl().setVal(BigInteger.ZERO);
        numPr.addNewNumId().setVal(numId);
        CTInd ind = pPr.addNewInd();
        ind.setLeft(BigInteger.valueOf(720));
        ind.setHanging(BigInteger.valueOf(360));
        return new XWPFStyle(st);
    }

    private static XWPFStyle tableGridStyle() {
        // poi-ooxml-lite 5.4.1 缺少 CTTblPrBase 的 schema 资源，无法给样式挂 tblPr；
        // 表格边框改为在 addTable 中直接写入 CTTblPr，样式本身仅保留名称与 TableGrid id。
        CTStyle st = baseStyle("TableGrid", STStyleType.TABLE);
        st.addNewName().setVal("Table Grid");
        return new XWPFStyle(st);
    }

    private static void setBorder(CTBorder border) {
        border.setVal(STBorder.SINGLE);
        border.setSz(BigInteger.valueOf(4));
        border.setSpace(BigInteger.ZERO);
        border.setColor("auto");
    }

    private static XWPFStyle headerFooterStyle(String styleId, String name) {
        CTStyle st = baseStyle(styleId, STStyleType.PARAGRAPH);
        st.addNewName().setVal(name);
        st.addNewBasedOn().setVal("Normal");
        CTPPrGeneral pPr = st.addNewPPr();
        CTSpacing spacing = pPr.addNewSpacing();
        spacing.setAfter(BigInteger.ZERO);
        spacing.setLine(BigInteger.valueOf(240));
        spacing.setLineRule(STLineSpacingRule.AUTO);
        return new XWPFStyle(st);
    }
    private static void setFont(XWPFRun run, String name, Double size, Boolean bold, String color) {
        run.setFontFamily(name, XWPFRun.FontCharRange.ascii);
        run.setFontFamily(name, XWPFRun.FontCharRange.hAnsi);
        run.setFontFamily(name, XWPFRun.FontCharRange.eastAsia);
        if (size != null && size != 0) run.setFontSize(size);
        if (bold != null) run.setBold(bold);
        if (color != null) run.setColor(color);
    }

    private static void setRunText(XWPFRun run, String text) {
        if (text == null) text = "";
        if (text.indexOf('\n') < 0 && text.indexOf('\t') < 0) {
            run.setText(text);
            return;
        }
        int pos = 0;
        StringBuilder buf = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\n' || ch == '\t') {
                if (buf.length() > 0) {
                    run.setText(buf.toString(), pos++);
                    buf.setLength(0);
                }
                if (ch == '\n') run.addBreak(); else run.addTab();
            } else {
                buf.append(ch);
            }
        }
        if (buf.length() > 0) run.setText(buf.toString(), pos);
    }

    private static XWPFRun fieldRun(XWPFParagraph p, String instr, String placeholder) {
        XWPFRun run = p.createRun();
        CTR ctr = run.getCTR();
        CTFldChar b = ctr.addNewFldChar();
        b.setFldCharType(STFldCharType.BEGIN);
        CTText it = ctr.addNewInstrText();
        it.setStringValue(instr);
        it.setSpace(SpaceAttribute.Space.PRESERVE);
        CTFldChar s = ctr.addNewFldChar();
        s.setFldCharType(STFldCharType.SEPARATE);
        CTText t = ctr.addNewT();
        t.setStringValue(placeholder);
        t.setSpace(SpaceAttribute.Space.PRESERVE);
        CTFldChar e = ctr.addNewFldChar();
        e.setFldCharType(STFldCharType.END);
        return run;
    }

    private static XWPFParagraph firstParagraph(XWPFHeaderFooter hf) {
        if (hf.getParagraphs().isEmpty()) return hf.createParagraph();
        return hf.getParagraphs().get(0);
    }

    private static void buildHeaderFooter(XWPFDocument d, String headerText) {
        XWPFHeader firstHeader = d.createHeader(HeaderFooterType.FIRST);
        XWPFParagraph fhp = firstParagraph(firstHeader);
        fhp.setStyle("Header");
        fhp.setAlignment(ParagraphAlignment.CENTER);
        XWPFFooter firstFooter = d.createFooter(HeaderFooterType.FIRST);
        XWPFParagraph ffp = firstParagraph(firstFooter);
        ffp.setStyle("Footer");

        XWPFHeader header = d.createHeader(HeaderFooterType.DEFAULT);
        XWPFParagraph hp = firstParagraph(header);
        hp.setStyle("Header");
        hp.setAlignment(ParagraphAlignment.CENTER);
        if (headerText != null && !headerText.isEmpty()) {
            XWPFRun r = hp.createRun();
            setRunText(r, headerText);
            setFont(r, BODY_FONT, 9.0, null, null);
        }
        XWPFFooter footer = d.createFooter(HeaderFooterType.DEFAULT);
        XWPFParagraph fp = firstParagraph(footer);
        fp.setStyle("Footer");
        fp.setAlignment(ParagraphAlignment.CENTER);
        XWPFRun r1 = fp.createRun();
        setRunText(r1, "第 ");
        setFont(r1, BODY_FONT, 9.0, null, null);
        fieldRun(fp, "PAGE", "1");
        XWPFRun r2 = fp.createRun();
        setRunText(r2, " 页");
        setFont(r2, BODY_FONT, 9.0, null, null);
        CTSectPr sp = d.getDocument().getBody().getSectPr();
        if (sp != null && !sp.isSetTitlePg()) sp.addNewTitlePg();
    }

    private static void addInline(XWPFParagraph p, String text, Double size) {
        String t = text == null ? "" : text;
        Matcher m = INLINE_SPLIT.matcher(t);
        int last = 0;
        List<String> parts = new ArrayList<>();
        while (m.find()) {
            parts.add(t.substring(last, m.start()));
            parts.add(m.group());
            last = m.end();
        }
        parts.add(t.substring(last));
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (part.startsWith("**") && part.endsWith("**")) {
                XWPFRun run = p.createRun();
                setRunText(run, part.substring(2, part.length() - 2));
                setFont(run, BODY_FONT, size, Boolean.TRUE, null);
            } else if (part.startsWith("【待补充")) {
                XWPFRun run = p.createRun();
                setRunText(run, part);
                setFont(run, BODY_FONT, size, Boolean.TRUE, "C00000");
                run.setTextHighlightColor("yellow");
            } else {
                XWPFRun run = p.createRun();
                setRunText(run, part);
                setFont(run, BODY_FONT, size, null, null);
            }
        }
    }

    private static void addHeading(XWPFDocument d, String text, int level) {
        XWPFParagraph p = d.createParagraph();
        if (level <= 0) p.setStyle("Title"); else p.setStyle("Heading" + level);
        XWPFRun r = p.createRun();
        setRunText(r, text == null ? "" : text);
    }

    private static void setCellWidth(XWPFTableCell cell, int twips) {
        CTTc ctTc = cell.getCTTc();
        CTTcPr tcPr = ctTc.isSetTcPr() ? ctTc.getTcPr() : ctTc.addNewTcPr();
        CTTblWidth tcW = tcPr.isSetTcW() ? tcPr.getTcW() : tcPr.addNewTcW();
        tcW.setW(BigInteger.valueOf(twips));
        tcW.setType(STTblWidth.DXA);
    }

    private static void addTable(XWPFDocument d, List<List<String>> rows) {
        if (rows.isEmpty()) return;
        int ncol = 0;
        for (List<String> r : rows) ncol = Math.max(ncol, r.size());
        if (ncol == 0) return;
        XWPFTable table = d.createTable(rows.size(), ncol);
        table.setStyleID("TableGrid");
        table.setTableAlignment(TableRowAlign.CENTER);
        CTTbl ctTbl = table.getCTTbl();
        CTTblPr tblPr = ctTbl.getTblPr();
        if (tblPr == null) tblPr = ctTbl.addNewTblPr();
        CTTblBorders borders = tblPr.isSetTblBorders() ? tblPr.getTblBorders() : tblPr.addNewTblBorders();
        setBorder(borders.isSetTop() ? borders.getTop() : borders.addNewTop());
        setBorder(borders.isSetLeft() ? borders.getLeft() : borders.addNewLeft());
        setBorder(borders.isSetBottom() ? borders.getBottom() : borders.addNewBottom());
        setBorder(borders.isSetRight() ? borders.getRight() : borders.addNewRight());
        setBorder(borders.isSetInsideH() ? borders.getInsideH() : borders.addNewInsideH());
        setBorder(borders.isSetInsideV() ? borders.getInsideV() : borders.addNewInsideV());
        CTTblLayoutType layout = tblPr.isSetTblLayout() ? tblPr.getTblLayout() : tblPr.addNewTblLayout();
        layout.setType(STTblLayoutType.FIXED);

        int[] weights = new int[ncol];
        long totalWeight = 0;
        for (int j = 0; j < ncol; j++) {
            int longest = 0;
            for (List<String> r : rows) {
                int len = j < r.size() && r.get(j) != null ? cpLen(r.get(j)) : 0;
                if (len > longest) longest = len;
            }
            weights[j] = Math.min(Math.max(longest, 2), 28);
            totalWeight += weights[j];
        }
        if (totalWeight == 0) totalWeight = 1;
        int[] widths = new int[ncol];
        long totalWidth = 0;
        for (int j = 0; j < ncol; j++) {
            double cm = Math.max(1.1, 15.4 * weights[j] / (double) totalWeight);
            widths[j] = (int) Math.round(cm * 360000.0 / 635.0);
            totalWidth += widths[j];
        }
        CTTblGrid grid = ctTbl.getTblGrid();
        if (grid == null) grid = ctTbl.addNewTblGrid();
        while (grid.sizeOfGridColArray() < ncol) grid.addNewGridCol();
        for (int j = 0; j < ncol; j++) grid.getGridColArray(j).setW(BigInteger.valueOf(widths[j]));
        table.setWidth((int) totalWidth);

        for (int i = 0; i < rows.size(); i++) {
            XWPFTableRow row = table.getRow(i);
            List<String> r = rows.get(i);
            for (int j = 0; j < ncol; j++) {
                XWPFTableCell cell = row.getCell(j);
                setCellWidth(cell, widths[j]);
                XWPFParagraph p = cell.getParagraphs().isEmpty() ? cell.addParagraph() : cell.getParagraphs().get(0);
                p.setSpacingBetween(1.2);
                String text = j < r.size() && r.get(j) != null ? r.get(j) : "";
                addInline(p, text, 10.5);
                if (i == 0) {
                    for (XWPFRun run : p.getRuns()) run.setBold(true);
                }
            }
        }
        d.createParagraph();
    }

    private void renderMarkdownLite(XWPFDocument d, String text, int baseLevel) {
        String src = text == null ? "" : text;
        String[] lines = src.split("\\n", -1);
        int i = 0;
        while (i < lines.length) {
            String line = lines[i].stripTrailing();
            String s = line.strip();
            if (s.isEmpty()) {
                i++;
                continue;
            }
            if ("[[分页]]".equals(s)) {
                XWPFParagraph p = d.createParagraph();
                p.createRun().addBreak(BreakType.PAGE);
                i++;
                continue;
            }
            if (s.startsWith("|")) {
                List<List<String>> rows = new ArrayList<>();
                while (i < lines.length && lines[i].strip().startsWith("|")) {
                    String row = stripChars(lines[i].strip(), "|");
                    String[] rawCells = row.split("\\|", -1);
                    List<String> cells = new ArrayList<>();
                    for (String c : rawCells) cells.add(c.strip());
                    boolean separator = true;
                    for (String c : cells) {
                        if (!c.isEmpty() && !CELL_SEP_RE.matcher(c).matches()) {
                            separator = false;
                            break;
                        }
                    }
                    if (!separator) rows.add(cells);
                    i++;
                }
                addTable(d, rows);
                continue;
            }
            Matcher hm = HEADING_RE.matcher(s);
            if (hm.matches()) {
                int lvl = Math.min(4, baseLevel + hm.group(1).length());
                addHeading(d, hm.group(2).strip(), lvl);
                i++;
                continue;
            }
            Matcher im = IMAGE_RE.matcher(s);
            if (im.matches()) {
                long fileId;
                try {
                    fileId = Long.parseLong(im.group(2));
                } catch (NumberFormatException e) {
                    fileId = -1L;
                }
                addImage(d, fileId, im.group(1));
                i++;
                continue;
            }
            if (s.startsWith("- ") || s.startsWith("* ") || s.startsWith("• ")) {
                XWPFParagraph p = d.createParagraph();
                p.setStyle("ListBullet");
                addInline(p, s.substring(2).strip(), null);
                i++;
                continue;
            }
            if (s.startsWith("> ")) {
                XWPFParagraph p = d.createParagraph();
                p.setIndentationLeft(454);
                addInline(p, s.substring(2), null);
                for (XWPFRun r : p.getRuns()) r.setItalic(true);
                i++;
                continue;
            }
            XWPFParagraph p = d.createParagraph();
            if (!NO_INDENT_RE.matcher(s).lookingAt()) p.setIndentationFirstLine(480);
            addInline(p, s, null);
            i++;
        }
    }

    private void addImage(XWPFDocument d, long fileId, String caption) {
        Map<String, Object> f = fileId < 0 ? null : db.get("files", fileId);
        String stored = f == null ? "" : str(f.get("stored_path"));
        Path local = null;
        if (!stored.isEmpty()) {
            try {
                Path candidate = Path.of(stored);
                if (Files.isRegularFile(candidate)) local = candidate;
            } catch (Exception ignored) {
                // 不是合法的本地路径时，继续按存储对象 key 查找
            }
        }
        boolean remote = local == null && !stored.isEmpty() && storage != null && storage.exists(stored);
        if (local == null && !remote) {
            XWPFParagraph p = d.createParagraph();
            addInline(p, "【待补充：图片「" + caption + "」文件缺失】", null);
            return;
        }
        try {
            byte[] bytes;
            if (local != null) {
                bytes = Files.readAllBytes(local);
            } else {
                try (InputStream in = storage.get(stored)) {
                    if (in == null) throw new IOException("文件缺失");
                    bytes = in.readAllBytes();
                }
            }
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img == null || img.getWidth() <= 0) throw new IOException("不支持的图片格式");
            int widthEmu = 14 * 360000;
            int heightEmu = (int) Math.round(widthEmu * (img.getHeight() / (double) img.getWidth()));
            int picType = detectPictureType(bytes);
            if (picType <= 0) throw new IOException("不支持的图片格式");
            String filename = local != null ? String.valueOf(local.getFileName())
                    : stored.substring(Math.max(stored.lastIndexOf('/'), stored.lastIndexOf('\\')) + 1);
            if (filename.isEmpty()) filename = "image";
            if (filename.lastIndexOf('.') <= 0) {
                String ext;
                if (picType == Document.PICTURE_TYPE_JPEG) ext = ".jpg";
                else if (picType == Document.PICTURE_TYPE_PNG) ext = ".png";
                else if (picType == Document.PICTURE_TYPE_GIF) ext = ".gif";
                else if (picType == Document.PICTURE_TYPE_BMP) ext = ".bmp";
                else ext = ".img";
                filename += ext;
            }
            XWPFParagraph p = d.createParagraph();
            p.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun r = p.createRun();
            try (InputStream in = new ByteArrayInputStream(bytes)) {
                r.addPicture(in, picType, filename, widthEmu, heightEmu);
            }
            XWPFParagraph cp = d.createParagraph();
            cp.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun cr = cp.createRun();
            setRunText(cr, caption == null ? "" : caption);
            setFont(cr, BODY_FONT, 10.0, null, null);
        } catch (Exception e) {
            XWPFParagraph p = d.createParagraph();
            addInline(p, "【待补充：图片「" + caption + "」无法插入，请手动放入】", null);
        }
    }

    private static int detectPictureType(byte[] b) {
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return Document.PICTURE_TYPE_PNG;
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) return Document.PICTURE_TYPE_JPEG;
        if (b.length >= 3 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return Document.PICTURE_TYPE_GIF;
        if (b.length >= 2 && b[0] == 'B' && b[1] == 'M') return Document.PICTURE_TYPE_BMP;
        return 0;
    }

    private Path saveDoc(XWPFDocument d, String filename) throws IOException {
        Path dir = Path.of(props.getDataDir(), "exports");
        Files.createDirectories(dir);
        Path out = dir.resolve(filename).normalize();
        try (OutputStream os = Files.newOutputStream(out)) {
            d.write(os);
        }
        return out;
    }

    private static String sanitizeFilename(String name) {
        StringBuilder sb = new StringBuilder();
        for (char ch : name.toCharArray()) {
            if ("\\/:*?\"<>|".indexOf(ch) >= 0) sb.append("_"); else sb.append(ch);
        }
        return sb.toString();
    }

    private static String orStr(Object primary, Map<String, Object> ki, String key) {
        String v = str(primary);
        if (!v.isEmpty()) return v;
        return str(ki.get(key));
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v) {
        if (v instanceof Map<?, ?> m) return (Map<String, Object>) m;
        return new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object v) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (v instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
            }
        }
        return out;
    }

    private static long asLong(Object v) {
        if (v instanceof Number n) return n.longValue();
        if (v instanceof String s) {
            String t = s.strip();
            if (t.isEmpty()) return 0L;
            try {
                return Long.parseLong(t);
            } catch (NumberFormatException e) {
                try {
                    return (long) Double.parseDouble(t);
                } catch (NumberFormatException ignored) {
                    return 0L;
                }
            }
        }
        return 0L;
    }

    private static double asDouble(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) return Double.parseDouble(s.strip().replace(",", ""));
        return 0.0;
    }

    private static int cpLen(String s) {
        return s.codePointCount(0, s.length());
    }

    private static String cpPrefix(String s, int n) {
        if (s == null) return "";
        int cp = s.codePointCount(0, s.length());
        if (cp <= n) return s;
        int end = s.offsetByCodePoints(0, n);
        return s.substring(0, end);
    }

    private static String stripChars(String s, String chars) {
        int start = 0;
        int end = s.length();
        while (start < end && chars.indexOf(s.charAt(start)) >= 0) start++;
        while (end > start && chars.indexOf(s.charAt(end - 1)) >= 0) end--;
        return s.substring(start, end);
    }
}
