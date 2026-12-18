package com.paywatch.notification.domain;

/** SENT: delivered (simulated by a log line). SUPPRESSED: over the rate limit, recorded but not delivered. */
public enum NotificationStatus { SENT, SUPPRESSED }
