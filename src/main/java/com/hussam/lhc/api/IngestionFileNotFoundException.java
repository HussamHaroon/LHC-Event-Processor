package com.hussam.lhc.api;

/**
 * Signals that the requested file does not exist in the ingestion directory.
 */
public class IngestionFileNotFoundException extends RuntimeException {

    /**
     * Constructs a new IngestionFileNotFoundException with the given message.
     *
     * @param message the description of the missing file
     */
    public IngestionFileNotFoundException(String message) {
        super(message);
    }
}
