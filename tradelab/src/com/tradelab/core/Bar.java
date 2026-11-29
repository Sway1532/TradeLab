package com.tradelab.core;

/** One OHLCV bar. {@code time} is the timestamp as the data source wrote it; {@code epochMs} is the same instant parsed. */
public record Bar(String time, long epochMs, double open, double high, double low, double close, double volume) {}
