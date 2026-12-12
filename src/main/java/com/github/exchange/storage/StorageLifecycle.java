package com.github.exchange.storage;

public interface StorageLifecycle {
    void init();
    void shutdown();

    boolean beginTransaction();
    boolean commitTransaction();
    void rollbackTransaction();
    default boolean isLastCommitUncertain() {
        return false;
    }
    boolean isOperational();
}
