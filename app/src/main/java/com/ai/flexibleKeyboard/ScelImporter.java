package com.ai.flexibleKeyboard;

import android.content.Context;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 搜狗细胞词库（.scel）导入器。
 *
 * <p>搜狗官方细胞词库为专有格式且未开放再分发授权，因此**不随 APK 分发**；
 * 用户可从搜狗输入法官网自行下载 .scel，再通过本类导入到应用私有目录，
 * 与大词库合并后由 ImeEngine 加载（文件：files/user_dict.tsv.gz）。
 *
 * <p>格式（小端，字符均为 UTF-16LE）：
 * <ul>
 *   <li>0x0000 起为词库信息（名称 0x130、类型 0x338、说明 0x540、示例 0xD40）</li>
 *   <li>0x1540 起为拼音表：固定 4 字节头 0x9D010000，随后是 (index:u16, len:u16, str) 列表，至 0x2628</li>
 *   <li>0x2628 起为词条表：重复 { 同音词数:u16, 拼音字节数:u16, 拼音索引数组, 词条... }，
 *       单个词条为 (词长:u16, 词, 附加信息长度:u16, 附加信息)</li>
 * </ul>
 */
final class ScelImporter {

    static final String USER_DICT = "user_dict.tsv.gz";

    private static final int PINYIN_TABLE_START = 0x1540;
    private static final int PINYIN_TABLE_END = 0x2628;
    private static final int WORD_TABLE_START = 0x2628;
    private static final int MAX_ENTRIES = 300000;

    private ScelImporter() {
    }

    static File userDictFile(Context context) {
        return new File(context.getFilesDir(), USER_DICT);
    }

    /** 导入结果：新增条数（已存在的不重复计数） */
    static int importFrom(Context context, Uri uri) throws IOException {
        byte[] data = readAll(context, uri);
        List<String[]> entries = parse(data);
        if (entries.isEmpty()) {
            throw new IOException("未能从该文件解析出词条，可能不是搜狗 .scel 词库");
        }
        return merge(context, entries);
    }

    /**
     * 统一入口：自动识别 .scel（二进制）与该仓库爬虫产出的文本词库。
     *
     * <p>文本词库格式（Scel2Txt.py / Mergetxt.py 的输出，每行一条）：
     * <pre>'ni'hao 你好</pre>
     * 也兼容「词 拼音」顺序、逗号/制表符分隔、UTF-8 与 GBK 编码。
     */
    static int importAny(Context context, Uri uri) throws IOException {
        byte[] data = readAll(context, uri);
        boolean isScel = data.length > WORD_TABLE_START
                && (data[PINYIN_TABLE_START] & 0xFF) == 0x9D
                && (data[PINYIN_TABLE_START + 1] & 0xFF) == 0x01;
        List<String[]> entries = isScel ? parse(data) : parseTxt(decodeText(data));
        if (entries.isEmpty()) {
            throw new IOException(isScel
                    ? "未能从该 .scel 解析出词条"
                    : "未能从该文本词库解析出词条（期望每行形如 'ni'hao 你好）");
        }
        return merge(context, entries);
    }

    /** 把解析结果并入用户词库，返回新增条数 */
    private static int merge(Context context, List<String[]> entries) throws IOException {
        Map<String, String> merged = new LinkedHashMap<>();
        File target = userDictFile(context);
        if (target.exists()) {
            for (String[] e : readUserDict(context)) {
                merged.put(e[0] + "\t" + e[1], e[2]);
            }
        }
        int base = merged.size();
        int added = 0;
        for (String[] e : entries) {
            String key = e[0] + "\t" + e[1];
            if (!merged.containsKey(key)) {
                merged.put(key, e[2]);
                added++;
            }
        }
        writeUserDict(context, merged);
        // 返回真实增量（可能因已存在而小于解析条数），便于界面提示
        return Math.max(added, merged.size() - base);
    }

    static int countUserDict(Context context) {
        File f = userDictFile(context);
        if (!f.exists()) {
            return 0;
        }
        return readUserDict(context).size();
    }

    static void clearUserDict(Context context) {
        File f = userDictFile(context);
        if (f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static List<String[]> readUserDict(Context context) {
        List<String[]> out = new ArrayList<>();
        File f = userDictFile(context);
        if (!f.exists()) {
            return out;
        }
        try (GZIPInputStream gz = new GZIPInputStream(new FileInputStream(f))) {
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(gz, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                String[] p = line.split("\t");
                if (p.length == 3) {
                    out.add(p);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void writeUserDict(Context context, Map<String, String> entries) throws IOException {
        try (GZIPOutputStream gz = new GZIPOutputStream(new FileOutputStream(userDictFile(context)));
             OutputStreamWriter w = new OutputStreamWriter(gz, "UTF-8")) {
            StringBuilder sb = new StringBuilder(1 << 16);
            for (Map.Entry<String, String> e : entries.entrySet()) {
                sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
                if (sb.length() > 60000) {
                    w.write(sb.toString());
                    sb.setLength(0);
                }
            }
            w.write(sb.toString());
        }
    }

    private static byte[] readAll(Context context, Uri uri) throws IOException {
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IOException("无法读取所选文件");
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 20);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 64 << 20) {
                    throw new IOException("词库文件过大（>64MB）");
                }
            }
            return bos.toByteArray();
        }
    }

    // ---------------------------------------------------------------- 解析

    private static int u16(byte[] d, int pos) {
        return (d[pos] & 0xFF) | ((d[pos + 1] & 0xFF) << 8);
    }

    private static String utf16(byte[] d, int pos, int byteLen) {
        StringBuilder sb = new StringBuilder(byteLen / 2);
        for (int i = 0; i + 1 < byteLen; i += 2) {
            char c = (char) u16(d, pos + i);
            if (c != 0 && c != '\u3000') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static List<String[]> parse(byte[] d) {
        List<String[]> out = new ArrayList<>();
        if (d == null || d.length <= WORD_TABLE_START) {
            return out;
        }

        // 1. 拼音表
        List<String> pinyins = new ArrayList<>(512);
        int p = PINYIN_TABLE_START + 4;
        while (p + 4 <= PINYIN_TABLE_END && p + 4 <= d.length) {
            p += 2; // index，始终递增，跳过
            int len = u16(d, p);
            p += 2;
            if (len <= 0 || p + len > d.length) {
                break;
            }
            pinyins.add(utf16(d, p, len));
            p += len;
        }
        if (pinyins.isEmpty()) {
            return out;
        }

        // 2. 词条表
        p = WORD_TABLE_START;
        int guard = 0;
        while (p + 4 <= d.length) {
            int wordCount = u16(d, p);
            p += 2;
            int pyBytes = u16(d, p);
            p += 2;
            if (wordCount == 0 || pyBytes == 0 || p + pyBytes > d.length) {
                break;
            }
            StringBuilder py = new StringBuilder(pyBytes);
            for (int i = 0; i + 1 < pyBytes; i += 2) {
                int idx = u16(d, p + i);
                if (idx < 0 || idx >= pinyins.size()) {
                    py.setLength(0);
                    break;
                }
                if (py.length() > 0) {
                    py.append('\'');
                }
                py.append(pinyins.get(idx));
            }
            p += pyBytes;
            String pinyin = py.toString();
            for (int k = 0; k < wordCount && p + 2 <= d.length; k++) {
                int wlen = u16(d, p);
                p += 2;
                if (p + wlen > d.length) {
                    return out;
                }
                String word = utf16(d, p, wlen);
                p += wlen;
                if (p + 2 > d.length) {
                    return out;
                }
                int extra = u16(d, p);
                p += 2;
                p += Math.max(0, extra);
                if (!word.isEmpty() && pinyin.split("'").length == word.length()) {
                    // 词频：按文件内顺序递减，保证靠前的词更靠前，但不低于 700
                    int freq = Math.max(700, 3000 - (out.size() / 20));
                    out.add(new String[]{word, pinyin, String.valueOf(freq)});
                }
                if (out.size() >= MAX_ENTRIES) {
                    return out;
                }
            }
            if (++guard > 2000000) {
                break;
            }
        }
        return out;
    }

    // ------------------------------------------------- 文本词库（爬虫产出）解析

    /** 严格 UTF-8 → GBK 回退，兼容 Windows 下爬虫脚本写出的文件 */
    private static String decodeText(byte[] d) {
        if (d.length >= 3 && (d[0] & 0xFF) == 0xEF && (d[1] & 0xFF) == 0xBB && (d[2] & 0xFF) == 0xBF) {
            return new String(d, 3, d.length - 3, Charset.forName("UTF-8"));
        }
        try {
            return Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(d)).toString();
        } catch (CharacterCodingException ignored) {
        }
        try {
            return new String(d, Charset.forName("GBK"));
        } catch (Exception ignored) {
            return new String(d, Charset.forName("UTF-8"));
        }
    }

    /**
     * 解析 {@code 'ni'hao 你好} 这类文本词库。
     *
     * <p>兼容：拼音在前 / 词在前、空格或制表符分隔、行首 # 注释、ü 写作 ü 或 v。
     * 只收「音节数 == 字数」的词条，与内置词库的约束保持一致。
     */
    static List<String[]> parseTxt(String text) {
        List<String[]> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        for (String rawLine : text.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int sp = -1;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == ' ' || c == '\t' || c == ',' || c == '\u3000') {
                    sp = i;
                    break;
                }
            }
            if (sp <= 0) {
                continue;
            }
            String first = line.substring(0, sp).trim();
            String second = line.substring(sp + 1).trim();
            if (first.isEmpty() || second.isEmpty()) {
                continue;
            }
            String pinyin;
            String word;
            if (looksLikePinyin(first)) {
                pinyin = normalizePinyin(first);
                word = second;
            } else if (looksLikePinyin(second)) {
                word = first;
                pinyin = normalizePinyin(second);
            } else {
                continue;
            }
            if (word.isEmpty() || pinyin.isEmpty()) {
                continue;
            }
            for (int i = 0; i < word.length(); i++) {
                if (Character.isWhitespace(word.charAt(i))) {
                    word = "";
                    break;
                }
            }
            if (word.isEmpty() || pinyin.split("'").length != word.length()) {
                continue;
            }
            int freq = Math.max(700, 3000 - (out.size() / 20));
            out.add(new String[]{word, pinyin, String.valueOf(freq)});
            if (out.size() >= MAX_ENTRIES) {
                break;
            }
        }
        return out;
    }

    private static boolean looksLikePinyin(String s) {
        if (s.isEmpty()) {
            return false;
        }
        int letters = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' || c == ';' || c == 'ü') {
                continue;
            }
            if (c >= 'a' && c <= 'z') {
                letters++;
                continue;
            }
            if (c >= 'A' && c <= 'Z') {
                letters++;
                continue;
            }
            return false;
        }
        return letters > 0;
    }

    /** 规整拼音：统一小写、ü→v（与词库一致）、压缩多余分隔符 */
    private static String normalizePinyin(String s) {
        String t = s.replace('\u2019', '\'').replace('ü', 'v').replace('Ü', 'v')
                .replace('Ü', 'V').toLowerCase(java.util.Locale.ROOT);
        StringBuilder sb = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '\'') {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\'') {
                    sb.append('\'');
                }
            } else if ((c >= 'a' && c <= 'z') || c == ';') {
                sb.append(c);
            }
        }
        while (sb.length() > 0 && sb.charAt(0) == '\'') {
            sb.deleteCharAt(0);
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\'') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }
}