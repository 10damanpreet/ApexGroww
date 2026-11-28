package com.apexpulse.market.exception;

/** Thrown when reading, importing, or exporting market/portfolio files fails. */
public class FileStorageException extends MarketException {
    public FileStorageException(String message) {
        super("FILE_IO_ERROR", 500, message);
    }

    public FileStorageException(String message, Throwable cause) {
        super("FILE_IO_ERROR", 500, message, cause);
    }
}
