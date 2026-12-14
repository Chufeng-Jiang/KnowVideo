package com.example.server.common;

/**
 * Unified API response envelope.
 *
 * <p>Convention: {@code code == 0} means success; nonzero means a business/system error. HTTP
 * status conveys transport semantics; business semantics reside in {@code code} . This gives the
 * frontend a fixed structure for success and failure without endpoint-specific parsers.
 *
 * @param <T> Business data type
 */
public record Result<T>(int code, String message, T data) {

  /** Success business code. */
  public static final int SUCCESS_CODE = 0;

  private static final String SUCCESS_MESSAGE = "success";

  public static <T> Result<T> ok(T data) {
    return new Result<>(SUCCESS_CODE, SUCCESS_MESSAGE, data);
  }

  public static <T> Result<T> ok() {
    return new Result<>(SUCCESS_CODE, SUCCESS_MESSAGE, null);
  }

  public static <T> Result<T> error(int code, String message) {
    return new Result<>(code, message, null);
  }

  public static <T> Result<T> error(ErrorCode errorCode, String message) {
    return new Result<>(errorCode.code(), message, null);
  }
}
