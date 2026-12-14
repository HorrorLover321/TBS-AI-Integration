package net.tbsai.event;

/**
 * Typed outcome for TBS random event execution attempts, shared by chat turns and /tbsai event.
 */
public enum EventOutcome {
    EXECUTED,
    UNKNOWN_ID,
    EVENTS_DISABLED,
    RATE_LIMITED,
    NOT_REGISTERED,
    CANNOT_EXECUTE,
    FAILED
}
