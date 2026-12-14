package com.hussam.lhc.api;

/**
 * Signals that an ingestion request cannot be accepted because an ingestion
 * pipeline is already running.
 */
public class IngestionAlreadyRunningException extends RuntimeException {

    /**
     * Constructs a new IngestionAlreadyRunningException with the given message.
     *
     * @param message the description of the refused request
     */
    public IngestionAlreadyRunningException(String message) {
        super(message);
    }
}
