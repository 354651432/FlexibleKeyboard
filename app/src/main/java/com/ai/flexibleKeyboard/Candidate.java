package com.ai.flexibleKeyboard;

/** 候选词与词库条目模型（供引擎与各视图共用） */

final class Candidate {
    final String text;
    final int consumedKeys;
    final int score;
    final boolean isSentenceOrPhrase;

    Candidate(String text, int consumedKeys, int score, boolean isSentenceOrPhrase) {
        this.text = text;
        this.consumedKeys = consumedKeys;
        this.score = score;
        this.isSentenceOrPhrase = isSentenceOrPhrase;
    }
}
