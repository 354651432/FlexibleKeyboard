package com.ai.flexibleKeyboard;

/** 候选词与词库条目模型（供引擎与各视图共用） */

final class WordEntry {
    final String word;
    final String pinyinJoined; // 用 "'" 分隔，如 "jin'tian"
    final int freq;

    WordEntry(String word, String pinyinJoined, int freq) {
        this.word = word;
        this.pinyinJoined = pinyinJoined;
        this.freq = freq;
    }
}
