package com.example.server.exception;

import com.example.server.common.ErrorCode;

/**
 * Business exception carrying {@link ErrorCode} and a safe user-facing message.
 *
 * <p>Business logic throws this exception for expected failures (duplicates, rate limits,
 * unauthorized access, missing resources). {@code ApiExceptionHandler} converts it to a response
 * with a business code and an appropriate HTTP status: {@code Result}, avoiding repeated manual
 * calls to {@code ResponseEntity.status(...).body(...)}。
 */
public class BusinessException extends RuntimeException {

  private final ErrorCode errorCode;

  public BusinessException(ErrorCode errorCode, String message) {
    super(message);
    this.errorCode = errorCode;
  }

  public ErrorCode errorCode() {
    return errorCode;
  }
}
