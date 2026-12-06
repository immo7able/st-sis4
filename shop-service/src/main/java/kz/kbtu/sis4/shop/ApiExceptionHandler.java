package kz.kbtu.sis4.shop;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {

    /** Hikari gave up waiting for a connection (connection-timeout = 1 s). */
    @ExceptionHandler({CannotCreateTransactionException.class, CannotGetJdbcConnectionException.class})
    public ResponseEntity<Map<String, String>> poolTimeout() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "db connection pool timeout"));
    }

    @ExceptionHandler(OrderService.EmptyCartException.class)
    public ResponseEntity<Map<String, String>> emptyCart() {
        return ResponseEntity.badRequest().body(Map.of("error", "cart is empty"));
    }

    @ExceptionHandler(OrderService.UnknownProductException.class)
    public ResponseEntity<Map<String, String>> unknownProduct() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "product not found"));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Map<String, String>> missingHeader(MissingRequestHeaderException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getHeaderName() + " header required"));
    }
}
