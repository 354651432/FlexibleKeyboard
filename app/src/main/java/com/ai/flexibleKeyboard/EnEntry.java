package com.ai.flexibleKeyboard;

/** 候选词与词库条目模型（供引擎与各视图共用） */

final class EnEntry {
    final String word;
    int freq;

    EnEntry(String word, int freq) {
        this.word = word;
        this.freq = freq;
    }
}
