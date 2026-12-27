package com.aireview.kb.chunk;

import com.aireview.config.AppProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 代码感知分块器：
 * 1) Markdown 优先按标题层级切分，headingPath 记录层级；
 * 2) 代码按 class / 方法边界切分；
 * 3) 超长段落再走「段落/行/硬切」单元化 + 目标长度打包 + 重叠滑窗。
 */
@Component
public class CodeAwareChunker {

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern CLASS_HEAD = Pattern.compile(
            "^\\s{0,8}(?:(?:public|private|protected|static|final|abstract|sealed|strictfp)\\s+)*(?:class|interface|enum|record|@interface)\\s+([A-Za-z_$][\\w$]*)");
    private static final Pattern FUNC_HEAD = Pattern.compile(
            "^\\s{0,8}(?:(?:public|private|protected|static|final|abstract|synchronized|native|default|async|export)\\s+)*(?:[A-Za-z_$][\\w$<>\\[\\],.?\\s]*\\s+)?([A-Za-z_$][\\w$]*)\\s*\\([^;]*$");
    private static final Set<String> NOT_FUNC = Set.of(
            "if", "for", "while", "switch", "catch", "return", "else", "do", "try", "synchronized", "new", "assert");

    private final AppProperties.Chunk cfg;

    public CodeAwareChunker(AppProperties props) {
        this.cfg = props.getChunk();
    }

    public List<ChunkData> chunk(CleanedText text, String docName) {
        List<Section> sections = text.code()
                ? codeSections(text.content(), docName)
                : markdownSections(text.content(), docName);
        List<ChunkData> out = new ArrayList<>();
        int seq = 1;
        for (Section section : sections) {
            List<String> pieces = packWithOverlap(section.text());
            for (String piece : pieces) {
                String content = piece.strip();
                if (content.length() < cfg.getMinSize()) {
                    continue;
                }
                out.add(new ChunkData(seq++, normalizePath(section.path()), content,
                        Tokenizer.keywords(content, cfg.getKeywordTopN()), estimateTokens(content)));
            }
        }
        return out;
    }

    private record Section(String path, String text) {
    }

    // ---------------------------------------------------------------- markdown

    private List<Section> markdownSections(String content, String docName) {
        List<Section> out = new ArrayList<>();
        List<String> headingStack = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        String currentPath = docName;
        for (String line : content.split("\n", -1)) {
            Matcher m = HEADING.matcher(line.strip());
            if (m.matches()) {
                flush(out, currentPath, buf);
                int level = m.group(1).length();
                while (headingStack.size() >= level) {
                    headingStack.remove(headingStack.size() - 1);
                }
                headingStack.add(m.group(2).trim());
                currentPath = String.join(" > ", headingStack);
            }
            buf.append(line).append('\n');
        }
        flush(out, currentPath, buf);
        return out;
    }

    private void flush(List<Section> out, String path, StringBuilder buf) {
        String text = buf.toString();
        if (!text.isBlank()) {
            out.add(new Section(path, text));
        }
        buf.setLength(0);
    }

    // -------------------------------------------------------------------- code

    private List<Section> codeSections(String content, String docName) {
        String[] lines = content.split("\n", -1);
        List<Section> out = new ArrayList<>();
        StringBuilder preamble = new StringBuilder();
        String currentType = null;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.strip();
            Matcher cm = CLASS_HEAD.matcher(trimmed);
            if (cm.find()) {
                currentType = cm.group(1);
                preamble.append(trimmed).append('\n');
                continue;
            }
            if (isBlockStart(trimmed, lines, i)) {
                int end = findBlockEnd(lines, i);
                String name = methodName(trimmed);
                String path = currentType == null ? name : currentType + " > " + name;
                StringBuilder block = new StringBuilder();
                for (int k = i; k <= end; k++) {
                    block.append(lines[k]).append('\n');
                }
                out.add(new Section(path, block.toString()));
                i = end;
                continue;
            }
            if (!trimmed.equals("}") && !trimmed.equals("};") && !trimmed.equals(")")) {
                preamble.append(line).append('\n');
            }
        }
        if (!preamble.toString().isBlank()) {
            out.add(0, new Section(currentType == null ? docName : currentType, preamble.toString()));
        }
        return out;
    }

    private boolean isBlockStart(String trimmed, String[] lines, int index) {
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
            return false;
        }
        Matcher fm = FUNC_HEAD.matcher(trimmed);
        if (!fm.matches()) {
            return false;
        }
        if (NOT_FUNC.contains(fm.group(1).toLowerCase(Locale.ROOT))) {
            return false;
        }
        if (trimmed.endsWith("{")) {
            return true;
        }
        // 允许 K&R 之外的写法：方法签名行，下一非空行是 "{"
        for (int k = index + 1; k < Math.min(lines.length, index + 3); k++) {
            String next = lines[k].strip();
            if (next.isEmpty()) {
                continue;
            }
            return next.equals("{");
        }
        return false;
    }

    private int findBlockEnd(String[] lines, int start) {
        int depth = 0;
        boolean opened = false;
        for (int i = start; i < lines.length; i++) {
            String line = lines[i];
            for (int c = 0; c < line.length(); c++) {
                char ch = line.charAt(c);
                if (ch == '{') {
                    depth++;
                    opened = true;
                } else if (ch == '}') {
                    depth--;
                }
            }
            if (opened && depth <= 0) {
                return i;
            }
        }
        return Math.min(lines.length - 1, start + 200);
    }

    private String methodName(String trimmed) {
        int p = trimmed.indexOf('(');
        if (p <= 0) {
            return "block";
        }
        String head = trimmed.substring(0, p).trim();
        int sp = head.lastIndexOf(' ');
        String name = sp >= 0 ? head.substring(sp + 1) : head;
        return name.isBlank() ? "block" : name;
    }

    // ------------------------------------------------------------- 打包与滑窗

    private List<String> packWithOverlap(String text) {
        int target = Math.max(120, cfg.getTargetSize());
        int overlap = Math.max(0, Math.min(cfg.getOverlap(), target / 2));
        List<String> units = splitUnits(text, target);
        List<String> chunks = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String unit : units) {
            if (cur.length() > 0 && cur.length() + unit.length() + 1 > target) {
                String done = cur.toString().strip();
                chunks.add(done);
                cur.setLength(0);
                String tail = overlapTail(done, overlap);
                if (!tail.isEmpty()) {
                    cur.append(tail).append('\n');
                }
            }
            cur.append(unit).append('\n');
        }
        String last = cur.toString().strip();
        if (!last.isEmpty()) {
            chunks.add(last);
        }
        // 尾部过小的块并入前一块，避免大量 < minSize 的碎块被丢弃
        if (chunks.size() >= 2) {
            String tailChunk = chunks.get(chunks.size() - 1);
            if (tailChunk.length() < cfg.getMinSize()) {
                String prev = chunks.get(chunks.size() - 2);
                if (prev.length() + tailChunk.length() + 1 <= cfg.getMaxSize()) {
                    chunks.set(chunks.size() - 2, prev + "\n" + tailChunk);
                    chunks.remove(chunks.size() - 1);
                }
            }
        }
        return chunks;
    }

    private List<String> splitUnits(String text, int max) {
        List<String> units = new ArrayList<>();
        for (String para : text.split("\n{2,}")) {
            String p = para.strip();
            if (p.isEmpty()) {
                continue;
            }
            if (p.length() <= max) {
                units.add(p);
                continue;
            }
            for (String line : p.split("\n")) {
                String l = line.stripTrailing();
                if (l.isBlank()) {
                    continue;
                }
                if (l.length() <= max) {
                    units.add(l.strip());
                } else {
                    for (int i = 0; i < l.length(); i += max) {
                        units.add(l.substring(i, Math.min(l.length(), i + max)));
                    }
                }
            }
        }
        return units;
    }

    private String overlapTail(String text, int overlap) {
        if (overlap <= 0 || text.length() <= overlap) {
            return "";
        }
        int start = text.length() - overlap;
        int nl = text.indexOf('\n', start);
        String tail = nl > 0 && nl < text.length() - 1 ? text.substring(nl + 1) : text.substring(start);
        return tail.strip();
    }

    private String normalizePath(String path) {
        String p = path == null ? "" : path.replaceAll("\\s+", " ").strip();
        return p.length() > 400 ? p.substring(0, 400) : p;
    }

    private int estimateTokens(String content) {
        return Math.max(1, (int) Math.ceil(content.length() / 2.0));
    }
}
