package com.ai.flexibleKeyboard;

/** 候选词与词库条目模型（供引擎与各视图共用） */

final class CharEntry {
    final String ch;
    final int freq;

    CharEntry(String ch, int freq) {
        this.ch = ch;
        this.freq = freq;
    }
}
