package com.tradelab.live;

/** Time source for the live runner. Tests swap in a simulated clock so days of trading run in seconds. */
public interface Clock {
    long now();

    void sleep(long ms) throws InterruptedException;

    Clock SYSTEM = new Clock() {
        @Override public long now() { return System.currentTimeMillis(); }
        @Override public void sleep(long ms) throws InterruptedException { Thread.sleep(ms); }
    };
}
