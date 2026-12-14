package com.hussam.lhc.api;

/**
 * Signals that an ingestion request is not acceptable, for example a file name
 * with a path element or a thread count outside the accepted range.
 */
public class IngestionValidationException extends RuntimeException {

    /**
     * Constructs a new IngestionValidationException with the given message.
     *
     * @param message the description of the rejected request
     */
    public IngestionValidationException(String message) {
        super(message);
    }
}
