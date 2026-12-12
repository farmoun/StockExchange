package com.github.exchange.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ReconciliationReport {
    private final int activeOrders;
    private final int escrowEntries;
    private final List<String> issues = new ArrayList<>();

    public ReconciliationReport(int activeOrders, int escrowEntries) {
        this.activeOrders = activeOrders;
        this.escrowEntries = escrowEntries;
    }

    public void issue(String issue) {
        issues.add(issue);
    }

    public int getActiveOrders() { return activeOrders; }
    public int getEscrowEntries() { return escrowEntries; }
    public List<String> getIssues() { return Collections.unmodifiableList(issues); }
    public boolean isHealthy() { return issues.isEmpty(); }
}
