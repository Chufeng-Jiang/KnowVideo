package com.example.server.controller;

import com.example.server.common.ErrorCode;
import com.example.server.common.Result;
import com.example.server.exception.BusinessException;
import com.example.server.service.AgentLoopService;
import com.example.server.service.VideoContextNotReadyException;
import jakarta.validation.ConstraintViolationException;
import java.util.NoSuchElementException;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/**
 * Global exception handling: convert exceptions to {@link Result}，with business codes in the body
 * and transport semantics in HTTP status.
 *
 * <p>Map client parameter errors to 4xx instead of fallback 500. Return controlled messages and log
 * internal details to prevent information leaks.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  // ---- Business exceptions: semantics follow the error code ----
  @ExceptionHandler(BusinessException.class)
  public ResponseEntity<Result<Void>> business(BusinessException error) {
    ErrorCode code = error.errorCode();
    return build(
        code.httpStatus(), code.code(), safe(error.getMessage(), "Request processing failed"));
  }

  // ---- Body Bean Validation failure -> 400 with field-level errors ----
  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<Result<Void>> invalidBody(MethodArgumentNotValidException error) {
    String detail =
        error.getBindingResult().getFieldErrors().stream()
            .map(fieldError -> fieldError.getField() + ": " + fieldError.getDefaultMessage())
            .collect(Collectors.joining("; "));
    return build(
        HttpStatus.BAD_REQUEST,
        ErrorCode.VALIDATION_FAILED.code(),
        detail.isBlank() ? "Request validation failed" : detail);
  }

  // ---- Request parameter @Validated constraint failure -> 400 ----
  @ExceptionHandler(ConstraintViolationException.class)
  public ResponseEntity<Result<Void>> invalidParam(ConstraintViolationException error) {
    String detail =
        error.getConstraintViolations().stream()
            .map(violation -> violation.getPropertyPath() + ": " + violation.getMessage())
            .collect(Collectors.joining("; "));
    return build(
        HttpStatus.BAD_REQUEST,
        ErrorCode.VALIDATION_FAILED.code(),
        detail.isBlank() ? "Request validation failed" : detail);
  }

  // ---- Other client errors (missing parameters, type mismatch, unreadable body, invalid
  // arguments) -> 400 ----
  @ExceptionHandler({
    MissingServletRequestParameterException.class,
    MissingServletRequestPartException.class,
    MissingRequestHeaderException.class,
    MethodArgumentTypeMismatchException.class,
    HttpMessageNotReadableException.class,
    IllegalArgumentException.class
  })
  public ResponseEntity<Result<Void>> badRequest(Exception error) {
    return build(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_ARGUMENT.code(), clientMessage(error));
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  public ResponseEntity<Result<Void>> methodNotAllowed(
      HttpRequestMethodNotSupportedException error) {
    return build(
        HttpStatus.METHOD_NOT_ALLOWED,
        ErrorCode.INVALID_ARGUMENT.code(),
        "Request method is not supported");
  }

  @ExceptionHandler(MaxUploadSizeExceededException.class)
  public ResponseEntity<Result<Void>> uploadTooLarge(MaxUploadSizeExceededException error) {
    return build(
        HttpStatus.PAYLOAD_TOO_LARGE,
        ErrorCode.PAYLOAD_TOO_LARGE.code(),
        "The uploaded file or request body exceeds the size limit. Use chunked upload or compress the file");
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  public ResponseEntity<Result<Void>> unsupportedMediaType(
      HttpMediaTypeNotSupportedException error) {
    return build(
        HttpStatus.UNSUPPORTED_MEDIA_TYPE,
        ErrorCode.UNSUPPORTED_MEDIA_TYPE.code(),
        "Request content type is not supported");
  }

  @ExceptionHandler(NoSuchElementException.class)
  public ResponseEntity<Result<Void>> notFound(NoSuchElementException error) {
    return build(
        HttpStatus.NOT_FOUND,
        ErrorCode.NOT_FOUND.code(),
        safe(error.getMessage(), "Resource not found"));
  }

  @ExceptionHandler(SecurityException.class)
  public ResponseEntity<Result<Void>> forbidden(SecurityException error) {
    return build(
        HttpStatus.FORBIDDEN,
        ErrorCode.FORBIDDEN.code(),
        safe(error.getMessage(), "Access denied"));
  }

  @ExceptionHandler(AgentLoopService.BudgetExceededException.class)
  public ResponseEntity<Result<Void>> budgetExceeded(
      AgentLoopService.BudgetExceededException error) {
    return build(
        HttpStatus.UNPROCESSABLE_ENTITY,
        ErrorCode.UNPROCESSABLE.code(),
        safe(error.getMessage(), "Task budget exceeded"));
  }

  @ExceptionHandler(VideoContextNotReadyException.class)
  public ResponseEntity<Result<Void>> videoContextNotReady(VideoContextNotReadyException error) {
    return build(
        HttpStatus.CONFLICT,
        ErrorCode.CONFLICT.code(),
        safe(error.getMessage(), "Video context is not ready"));
  }

  /**
   * CompletableFuture wraps worker exceptions in CompletionException. Unwrap before mapping so
   * asynchronous execution preserves 4xx/422 instead of returning 500.
   */
  @ExceptionHandler(CompletionException.class)
  public ResponseEntity<Result<Void>> asyncFailure(CompletionException error) {
    Throwable cause = error.getCause();
    while (cause instanceof CompletionException nested && nested.getCause() != null) {
      cause = nested.getCause();
    }
    if (cause instanceof BusinessException businessException) return business(businessException);
    if (cause instanceof AgentLoopService.BudgetExceededException budgetException) {
      return budgetExceeded(budgetException);
    }
    if (cause instanceof VideoContextNotReadyException contextException) {
      return videoContextNotReady(contextException);
    }
    if (cause instanceof NoSuchElementException notFoundException)
      return notFound(notFoundException);
    if (cause instanceof SecurityException securityException) return forbidden(securityException);
    if (cause instanceof IllegalArgumentException argumentException)
      return badRequest(argumentException);
    if (cause instanceof Exception exception) return internalError(exception);
    return internalError(error);
  }

  // ---- Fallback for genuinely unknown exceptions; do not expose details ----
  @ExceptionHandler(Exception.class)
  public ResponseEntity<Result<Void>> internalError(Exception error) {
    log.error("unhandled_request_error", error);
    return build(
        HttpStatus.INTERNAL_SERVER_ERROR,
        ErrorCode.INTERNAL_ERROR.code(),
        "Service temporarily unavailable");
  }

  private ResponseEntity<Result<Void>> build(HttpStatus status, int code, String message) {
    return ResponseEntity.status(status).body(Result.error(code, message));
  }

  /**
   * Application IllegalArgumentException messages are user-facing and may be returned directly. Use
   * generic messages for framework exceptions, which often contain internal details.
   */
  private String clientMessage(Exception error) {
    if (error instanceof IllegalArgumentException) {
      return safe(error.getMessage(), "Invalid request parameters");
    }
    return "Invalid request parameters";
  }

  private String safe(String message, String fallback) {
    return message == null || message.isBlank() ? fallback : message;
  }
}
