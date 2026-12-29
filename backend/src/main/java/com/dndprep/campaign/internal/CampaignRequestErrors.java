package com.dndprep.campaign.internal;

import static com.dndprep.shared.web.ProblemDetailExceptionHandler.validationProblem;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.core.JacksonException;

abstract class CampaignRequestErrors {

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadableBody(HttpMessageNotReadableException ex) {
        String field = "body";
        if (ex.getCause() instanceof JacksonException error && !error.getPath().isEmpty()) {
            StringBuilder path = new StringBuilder();
            for (var entry : error.getPath()) {
                if (entry.getPropertyName() != null) {
                    if (!path.isEmpty()) {
                        path.append('.');
                    }
                    path.append(entry.getPropertyName());
                } else {
                    path.append('[').append(entry.getIndex()).append(']');
                }
            }
            field = path.toString();
        }
        return validationProblem(Map.of(field, "Invalid JSON or unexpected field"));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail invalidParameters(HandlerMethodValidationException ex) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (var result : ex.getParameterValidationResults()) {
            errors.put(result.getMethodParameter().getParameterName(),
                result.getResolvableErrors().getFirst().getDefaultMessage());
        }
        return validationProblem(errors);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail invalidParameter(MethodArgumentTypeMismatchException ex) {
        return validationProblem(Map.of(ex.getName(), "Invalid parameter"));
    }
}
