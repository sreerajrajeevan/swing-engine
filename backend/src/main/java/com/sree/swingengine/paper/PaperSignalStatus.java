package com.sree.swingengine.paper;

public enum PaperSignalStatus {
    SIGNALLED, WAITING_FOR_ENTRY, FILLED, ENTRY_EXPIRED, STOPPED, TARGET_HIT, TIMEOUT, CANCELLED, UNAVAILABLE;
    public boolean terminal() { return this==ENTRY_EXPIRED||this==STOPPED||this==TARGET_HIT||this==TIMEOUT||this==CANCELLED||this==UNAVAILABLE; }
}
