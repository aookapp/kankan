package com.dayucg.kankan;

interface LiveSession {
    void play(String url);
    void pause();
    void resume();
    void release();
}
