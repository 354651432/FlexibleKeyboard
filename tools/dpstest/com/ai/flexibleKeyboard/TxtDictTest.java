package com.ai.flexibleKeyboard;

import java.util.List;

/** 仅用于本地验证文本词库解析（不参与 APK 打包） */
public final class TxtDictTest {
    public static void main(String[] args) {
        String txt = "# 头部注释\n"
                + "'ni'hao 你好\n"
                + "'yu'zhou 宇宙\n"
                + "世界 'shi'jie\n"
                + "人工智能\trengong'zhineng\n"   // 音节数与字数不符，应被丢弃
                + "只有词\n"
                + "\n"
                + "'lv'se 绿色\n";               // ü 写作 v
        List<String[]> list = ScelImporter.parseTxt(txt);
        System.out.println("entries=" + list.size());
        for (String[] e : list) {
            System.out.println(e[0] + " | " + e[1] + " | " + e[2]);
        }
    }
}