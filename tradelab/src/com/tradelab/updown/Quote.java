package com.tradelab.updown;

/** Best asks (price per contract, 0..1) and the contracts available at them. */
public record Quote(long time, double upAsk, double downAsk, double upSize, double downSize) {}
