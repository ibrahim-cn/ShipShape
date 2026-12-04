package com.shipshape.backend.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

import java.util.Map;

@ControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<Map<String, Object>> handleBadRequest(BadRequestException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(RequestCapacityException.class)
    public ResponseEntity<Map<String, Object>> handleCapacityExceeded(RequestCapacityException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleUploadLimit() {
        return ResponseEntity.status(413).body(Map.of("error", "Upload exceeds the server size limit"));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MultipartException.class})
    public ResponseEntity<Map<String, Object>> handleMalformedBody() {
        return ResponseEntity.badRequest().body(Map.of("error", "Request failed"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGeneric(Exception ex) {
        if (ex instanceof ErrorResponse response) {
            var status = response.getStatusCode();
            var standard = HttpStatus.resolve(status.value());
            String message = status.is4xxClientError() && standard != null ? standard.getReasonPhrase() : "Request failed";
            return ResponseEntity.status(status).headers(response.getHeaders()).body(Map.of("error", message));
        }
        return ResponseEntity.internalServerError().body(Map.of("error", "Request failed"));
    }
}
