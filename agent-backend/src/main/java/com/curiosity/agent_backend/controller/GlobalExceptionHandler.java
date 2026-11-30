package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.agent.AgentException;
import com.curiosity.agent_backend.service.PipelineConflict;
import com.curiosity.agent_backend.service.PipelineInputException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * Beklenen iş kuralı hatalarını (bulunamadı, geçersiz istek) 400 + okunur
 * mesaj olarak döndürür; yoksa hepsi mesajsız 500 olurdu ve arayüzde
 * kullanıcıya ne olduğu gösterilemezdi.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(PipelineConflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> conflict(RuntimeException error) {
        return Map.of("message", error.getMessage());
    }

    // Ücretli API onayı gerekiyor: arayüz kullanıcıya sorup ?allowPaidApi=true ile tekrar dener
    @ExceptionHandler(AgentException.PaidApiApprovalRequired.class)
    @ResponseStatus(HttpStatus.PAYMENT_REQUIRED)
    public Map<String, String> paidApproval(RuntimeException error) {
        return Map.of("message", error.getMessage(), "code", "PAID_API_APPROVAL_REQUIRED");
    }

    @ExceptionHandler(AgentException.class)
    @ResponseStatus(HttpStatus.BAD_GATEWAY)
    public Map<String, String> agentUnavailable(RuntimeException error) {
        return Map.of("message", error.getMessage());
    }

    @ExceptionHandler(RuntimeException.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public Map<String, String> unexpected(RuntimeException error) {
        logger.error("Unexpected backend exception: " + error.getClass().getName());
        return Map.of("message", "İşlem tamamlanamadı.");
    }

    @ExceptionHandler(PipelineInputException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handleBusinessError(PipelineInputException e) {
        return Map.of("message", e.getMessage() == null ? "Geçersiz istek." : e.getMessage());
    }
}
