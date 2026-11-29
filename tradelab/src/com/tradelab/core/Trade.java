package com.tradelab.core;

/** A completed round trip. {@code qty} is signed: positive for long, negative for short. */
public record Trade(String entryTime, String exitTime, double qty, double entryPrice, double exitPrice, double pnl) {}
