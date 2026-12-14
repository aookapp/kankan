package app.kankantv.player;

interface LiveSession {
    void play(String url);
    default void play(Catalog.Entry item) { play(item.url); }
    default void quality(StreamQuality quality) {}
    default void caption(String id) {}
    void pause();
    void resume();
    void release();
}
