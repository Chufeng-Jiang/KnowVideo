package com.example.server.common;

import org.springframework.http.HttpStatus;

/**
 * Business error codes with corresponding HTTP statuses.
 *
 * <p>Five-digit business codes align the first three digits with HTTP semantics and use the last
 * two for specific cases, making them recognizable to clients and alerts. The global handler uses
 * them to determine the response {@code code} and HTTP status.
 */
public enum ErrorCode {
  INVALID_ARGUMENT(40000, HttpStatus.BAD_REQUEST),
  VALIDATION_FAILED(40001, HttpStatus.BAD_REQUEST),
  UNAUTHORIZED(40100, HttpStatus.UNAUTHORIZED),
  FORBIDDEN(40300, HttpStatus.FORBIDDEN),
  NOT_FOUND(40400, HttpStatus.NOT_FOUND),
  UPLOAD_EXPIRED(41001, HttpStatus.GONE),
  CONFLICT(40900, HttpStatus.CONFLICT),
  PAYLOAD_TOO_LARGE(41300, HttpStatus.PAYLOAD_TOO_LARGE),
  UNSUPPORTED_MEDIA_TYPE(41500, HttpStatus.UNSUPPORTED_MEDIA_TYPE),
  UNPROCESSABLE(42200, HttpStatus.UNPROCESSABLE_ENTITY),
  RATE_LIMITED(42900, HttpStatus.TOO_MANY_REQUESTS),
  INTERNAL_ERROR(50000, HttpStatus.INTERNAL_SERVER_ERROR),
  SERVICE_UNAVAILABLE(50300, HttpStatus.SERVICE_UNAVAILABLE);

  private final int code;
  private final HttpStatus httpStatus;

  ErrorCode(int code, HttpStatus httpStatus) {
    this.code = code;
    this.httpStatus = httpStatus;
  }

  public int code() {
    return code;
  }

  public HttpStatus httpStatus() {
    return httpStatus;
  }
}
