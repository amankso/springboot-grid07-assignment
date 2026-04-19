package com.grid07.config;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

public class AppExceptions {

    @ResponseStatus(HttpStatus.NOT_FOUND)
    public static class ResourceNotFoundException extends RuntimeException {
        public ResourceNotFoundException(String message) {
            super(message);
        }
    }


    @ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
    public static class GuardrailException extends RuntimeException {
        public GuardrailException(String message) {
            super(message);
        }
    }

    @ResponseStatus(HttpStatus.CONFLICT)
    public static class DuplicateActionException extends RuntimeException {
        public DuplicateActionException(String message) {
            super(message);
        }
    }
}
