package net.tbsai.event;

/**
 * Typed outcome for Null contextual artifact execution attempts, shared by chat turns and /tbsai artifact.
 */
public enum ArtifactOutcome {
    EXECUTED,
    INVALID,
    ARTIFACTS_DISABLED,
    RATE_LIMITED,
    CANNOT_EXECUTE,
    FAILED
}
