package org.projects.backend.service.impl.file;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NameMatcherTest {
    @Test void ranksLiteralThenWordsAndApproximateMatches() {
        var match = new NameMatcher("report");
        assertTrue(match.score("REPORT") > match.score("report.pdf"));
        assertTrue(match.score("report.pdf") > match.score("my-report.pdf"));
        assertTrue(match.score("my-report.pdf") >= NameMatcher.LITERAL);
        assertTrue(match.score("report.pdf") > match.score("reprot.pdf"));
        assertTrue(match.score("reprot.pdf") > match.score("r-e-p-o-r-t"));
        assertTrue(match.score("r-e-p-o-r-t") > 0);
        assertEquals(0, match.score("rpt"));
        assertTrue(new NameMatcher("2025  年报").score("年报_2025.xlsx") > 0);
        assertEquals(0, new NameMatcher("2025  年报").score("年报_2024.xlsx"));
    }

    @Test void keepsSymbolsLiteralAndMatchesUnicodeCodePoints() {
        assertEquals(0, new NameMatcher("%_!").score("abc"));
        assertTrue(new NameMatcher("%_😀").score("%x_a😀") > 0);
        assertEquals(0, new NameMatcher("100%").score("100"));
        assertTrue(new NameMatcher("ＡＢＣ").score("abc") >= NameMatcher.LITERAL);
        assertTrue(new NameMatcher("年报").score("年度报告.pdf") > 0);
        assertTrue(new NameMatcher("数据结构笔记").score("数据与结构复习笔记") > 0);
        assertEquals(0, new NameMatcher("递归").score("归档"));
    }

    @Test void correctsShortChineseQueriesInsideLongerNames() {
        var notes = new NameMatcher("数据结构");
        assertTrue(notes.score("2025数据结够复习资料.pdf") > 0);
        assertTrue(notes.score("课程数据构结笔记") > 0);
        assertTrue(notes.score("数结构") > 0);
        assertTrue(new NameMatcher("计算鸡").score("计算机网络.pdf") > 0);
        assertEquals(0, new NameMatcher("报告").score("报表"));
        assertEquals(0, notes.score("数学建模"));
        assertEquals(0, notes.score("README.txt"));
    }

    @Test void protectsFileExtensionsWhenCorrectingTypos() {
        var matcher = new NameMatcher("reprot.pdf");
        assertTrue(matcher.score("Report.PDF") > 0);
        assertEquals(0, matcher.score("report.doc"));
        assertEquals(0, matcher.score("report.pfd"));
    }

    @Test void ranksPinyinBelowLiteralMatchesAndAboveSpellingCorrections() {
        var query = new NameMatcher("ShuJu");
        int exact = query.score("课程数据结构笔记.pdf");
        assertTrue(query.score("my_shuju.pdf") >= NameMatcher.LITERAL);
        assertTrue(exact < NameMatcher.LITERAL && exact > query.score("书籍"));
        assertTrue(query.score("书籍") > 0);
        assertTrue(new NameMatcher("ＳＪＪＧ").score("数据结构") > 0);
        assertTrue(new NameMatcher("复习 shuju 2025").score("2025数据结构复习.pdf") > 0);
        assertTrue(new NameMatcher("jie gou").score("数据结构") > 0);
        assertTrue(new NameMatcher("lvxing").score("旅行") > 0);
        assertTrue(new NameMatcher("lüxing").score("旅行") > 0);
    }

    @Test void boundsPinyinErrorsAtSyllableStartsInsideLongerNames() {
        String name = "2025课程数据结构复习.pdf";
        for (String q : new String[]{"shujx", "shuuju", "shjju", "shujujeigou", "shxjujiegxo"}) {
            var query = new NameMatcher(q);
            assertTrue(query.score(name) > 0, q);
            assertEquals(0, query.score("课程安排.pdf"), q);
            assertEquals(0, query.score("README.txt"), q);
            assertTrue(query.score(name) > 0, q);
        }
        assertEquals(0, new NameMatcher("shxj").score(name));
        assertEquals(0, new NameMatcher("shxjx").score(name));
        assertEquals(0, new NameMatcher("shxjujixgxo").score(name));
        assertEquals(0, new NameMatcher("hu").score("数据"));
        assertEquals(0, new NameMatcher("sj").score("数-据"));
        assertEquals(0, new NameMatcher("s").score("数据"));
    }

    @Test void protectsFileExtensionsForPinyinAndInitials() {
        for (String q : new String[]{"baogao.pdf", "baogoa.pdf", "bg.pdf"}) {
            var query = new NameMatcher(q);
            assertTrue(query.score("年度报告.PDF") > 0, q);
            assertEquals(0, query.score("年度报告.doc"), q);
            assertEquals(0, query.score("年度报告.pfd"), q);
        }
    }

    @Test void boundsSpellingErrorsAndReusesRowsWithoutLeakingState() {
        var query = new NameMatcher("notes");
        for (var name : new String[]{"ntoes.pdf", "nots", "n0tes", "my_notxes.docx"}) {
            int score = query.score(name);
            assertTrue(score > 0 && score < NameMatcher.LITERAL, name);
            assertEquals(0, query.score("north"));
        }
        assertEquals(0, new NameMatcher("202512345").score("202512346"));
        assertEquals(0, new NameMatcher("note").score("nots"));
        assertTrue(new NameMatcher("presentation").score("presnetatoin.pptx") > 0);
        assertEquals(0, new NameMatcher("presentation").score("prxsxntxtion"));
        assertTrue(new NameMatcher("note pdf").score("PDF_notes") > 0);
    }
}
