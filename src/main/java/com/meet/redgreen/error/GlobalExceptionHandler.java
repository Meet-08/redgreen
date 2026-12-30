package com.meet.redgreen.error;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(AppException.class)
    public ResponseEntity<Map<String, String>> handleApp(AppException ex) {
        if (ex.status().is5xxServerError()) {
            log.error("Application error [{}]: {}", ex.status().value(), ex.getMessage());
        } else {
            log.warn("Request rejected [{}]: {}", ex.status().value(), ex.getMessage());
        }
        Map<String, String> body = ex.code() == null
                ? Map.of("error", ex.publicMessage())
                : Map.of("error", ex.publicMessage(), "code", ex.code());
        return ResponseEntity.status(ex.status())
                .body(body);
    }

    @ExceptionHandler(EmptyResultDataAccessException.class)
    public ResponseEntity<Map<String, String>> handleNotFound() {
        return handleApp(new AppException.NotFound("Record"));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Map<String, String>> handleConflict() {
        return handleApp(new AppException.Conflict("Record already exists"));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, String>> handleConstraint(DataIntegrityViolationException ex) {
        String causeMsg = ex.getMostSpecificCause().getMessage();
        if (causeMsg != null && causeMsg.contains("violates check constraint")) {
            return handleApp(new AppException.BadRequest("Invalid input"));
        }
        log.error("Data integrity violation", ex);
        return handleApp(new AppException.Internal("Data integrity violation"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> handleUnexpected(Exception ex) {
        log.error("Unexpected error", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Something went wrong"));
    }
}
