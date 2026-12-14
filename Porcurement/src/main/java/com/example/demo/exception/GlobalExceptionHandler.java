package com.example.demo.exception;

import com.example.demo.dto.ValidationErrorResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ValidationErrorResponse> handleValidationExceptions(
            MethodArgumentNotValidException exception
    ) {
        ValidationErrorResponse response = new ValidationErrorResponse(
                "Validation Failed",
                fieldMessages(exception.getBindingResult().getFieldErrors()),
                LocalDateTime.now()
        );
        return ResponseEntity.badRequest().body(response);
    }

    private Map<String, String> fieldMessages(List<FieldError> fieldErrors) {
        Map<String, String> messages = new HashMap<>();
        for (FieldError error : fieldErrors) {
            messages.put(error.getField(), error.getDefaultMessage());
        }
        return messages;
    }
}
