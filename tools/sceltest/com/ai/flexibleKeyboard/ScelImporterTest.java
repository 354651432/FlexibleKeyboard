package com.ai.flexibleKeyboard;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/** 仅用于本地验证 ScelImporter.parse 的临时入口（不参与 APK 打包） */
public final class ScelImporterTest {
    public static void main(String[] args) throws Exception {
        byte[] data = Files.readAllBytes(Paths.get(args[0]));
        List<String[]> list = ScelImporter.parse(data);
        System.out.println("entries=" + list.size());
        for (String[] e : list) {
            System.out.println(e[0] + " | " + e[1] + " | " + e[2]);
        }
    }
}