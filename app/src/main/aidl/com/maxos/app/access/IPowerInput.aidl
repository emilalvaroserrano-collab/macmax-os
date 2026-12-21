package com.maxos.app.access;

/** Typed input only: there is deliberately no way to pass a command. */
interface IPowerInput {
    void destroy() = 16777114; // reserved by Shizuku
    boolean tap(int x, int y) = 1;
    boolean swipe(int x1, int y1, int x2, int y2, int ms) = 2;
    boolean drag(int x1, int y1, int x2, int y2, int ms) = 3;
    boolean text(String text) = 4;
    boolean key(String name) = 5;
}
