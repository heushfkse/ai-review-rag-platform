package com.aireview.review.service;

public class ReviewParseException extends RuntimeException {

    public ReviewParseException(String message) {
        super(message);
    }

    public ReviewParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
