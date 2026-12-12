package com.ai.flexibleKeyboard;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * 仅用于本地验证微软双拼解码（不参与 APK 打包）。
 * 用法：java com.ai.flexibleKeyboard.DoublePinTest <zh_dict.gz>
 */
public final class DoublePinTest {

    public static void main(String[] args) throws Exception {
        ImeEngine engine = new ImeEngine();

        // 用真实词库里的音节集填充 mValidPinyins，避免“凭空合法”
        Set<String> valid = new HashSet<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(new FileInputStream(args[0])), "UTF-8"))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] f = line.split("\t");
                if (f.length < 2) continue;
                for (String s : f[1].split("'")) {
                    if (!s.isEmpty()) valid.add(s);
                }
            }
        }
        Field fld = ImeEngine.class.getDeclaredField("mValidPinyins");
        fld.setAccessible(true);
        @SuppressWarnings("unchecked")
        Set<String> target = (Set<String>) fld.get(engine);
        target.addAll(valid);

        String[] cases = {
                // 零声母：o + 韵母键
                "oa", "oo", "oe", "oj", "ol", "o;", "ob", "or", "oy", "ov",
                "ow", "od", "os", "ot", "op", "ou",
                // 声母 + 韵母（含 ü 系列）
                "by", "bj", "b;", "n y".replace(" ", ""), "ly", "jy", "jt", "jr", "jp",
                "jv", "zv", "vu", "v;", "iy", "uy", "xy", "yq", "aq", "hq", "mp",
                // 兼容性必须失效（自然码写法）
                "aa", "ee", "ai", "an", "ao", "ei", "en", "er", "ah", "eg"
        };

        for (String c : cases) {
            List<String> out = engine.decodePair(c.charAt(0), c.charAt(1));
            System.out.printf("%-3s -> %s%n", c, out.isEmpty() ? "(空)" : out);
        }
    }
}