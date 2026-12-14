package com.ai.flexibleKeyboard;

/** 候选词与词库条目模型（供引擎与各视图共用） */

final class Candidate {
    final String text;
    final int consumedKeys;
    final int score;
    final boolean isSentenceOrPhrase;
    /** 快捷输入（时间/日期/星期等动态候选）：不上屏后进用户词库、不参与调频、不作为上一词 */
    final boolean isQuick;

    Candidate(String text, int consumedKeys, int score, boolean isSentenceOrPhrase) {
        this(text, consumedKeys, score, isSentenceOrPhrase, false);
    }

    Candidate(String text, int consumedKeys, int score, boolean isSentenceOrPhrase, boolean isQuick) {
        this.text = text;
        this.consumedKeys = consumedKeys;
        this.score = score;
        this.isSentenceOrPhrase = isSentenceOrPhrase;
        this.isQuick = isQuick;
    }

    /** 快捷输入候选 */
    static Candidate quick(String text, int consumedKeys) {
        return new Candidate(text, consumedKeys, Integer.MAX_VALUE, false, true);
    }
}