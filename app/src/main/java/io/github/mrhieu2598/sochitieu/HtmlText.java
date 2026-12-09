package io.github.mrhieu2598.sochitieu;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * HTML email to plain text close to Gmail's own plain-text view: each table row that
 * holds no nested table becomes one line "| cell | cell |", other blocks become lines.
 * The parsers in index.html are written against this shape.
 */
public final class HtmlText {
    private static final Set<String> BLOCK = new HashSet<>(Arrays.asList(
            "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "ul", "ol", "table", "tbody", "thead",
            "tfoot", "tr", "td", "th", "section", "article", "header", "footer", "center", "blockquote",
            "hr", "pre", "form"));
    private static final Set<String> SKIP = new HashSet<>(Arrays.asList(
            "style", "script", "head", "title", "meta", "noscript", "template"));
    private static final Pattern WS = Pattern.compile("[\\s\\u00a0\\u200b\\u200c\\u200d\\ufeff]+");
    private static final int MAX_DEPTH = 300;

    private final List<String> lines = new ArrayList<>();
    private final StringBuilder cur = new StringBuilder();

    public static String convert(String html) {
        Document d = Jsoup.parse(html);
        HtmlText h = new HtmlText();
        Element root = d.body() != null ? d.body() : d;
        h.walk(root, 0);
        h.flush();
        return String.join("\n", h.lines);
    }

    private static String clean(String s) {
        return WS.matcher(s).replaceAll(" ").trim();
    }

    private void flush() {
        String t = clean(cur.toString());
        if (!t.isEmpty()) lines.add(t);
        cur.setLength(0);
    }

    private static void inline(Node n, StringBuilder sb, int depth) {
        if (depth > MAX_DEPTH) return;
        if (n instanceof TextNode) {
            sb.append(((TextNode) n).getWholeText());
            return;
        }
        if (!(n instanceof Element)) return;
        Element e = (Element) n;
        String tag = e.normalName();
        if (SKIP.contains(tag)) return;
        if (tag.equals("br")) {
            sb.append(' ');
            return;
        }
        boolean b = BLOCK.contains(tag);
        if (b) sb.append(' ');
        for (Node c : e.childNodes()) inline(c, sb, depth + 1);
        if (b) sb.append(' ');
    }

    private void walk(Node n, int depth) {
        if (depth > MAX_DEPTH) return;
        for (Node c : n.childNodes()) {
            if (c instanceof TextNode) {
                cur.append(((TextNode) c).getWholeText());
                continue;
            }
            if (!(c instanceof Element)) continue;
            Element e = (Element) c;
            String tag = e.normalName();
            if (SKIP.contains(tag)) continue;
            if (tag.equals("tr") && e.selectFirst("table") == null) {
                flush();
                List<String> cells = new ArrayList<>();
                for (Element x : e.children()) {
                    String t = x.normalName();
                    if (t.equals("td") || t.equals("th")) {
                        StringBuilder sb = new StringBuilder();
                        inline(x, sb, depth + 1);
                        cells.add(clean(sb.toString()));
                    }
                }
                lines.add("| " + String.join(" | ", cells) + " |");
                continue;
            }
            if (tag.equals("br")) {
                flush();
                continue;
            }
            boolean b = BLOCK.contains(tag);
            if (b) flush();
            walk(e, depth + 1);
            if (b) flush();
        }
    }
}
