package app.kankantv.player;

interface LiveSession {
    void play(String url);
    void pause();
    void resume();
    void release();
}
