package io.github.dimasnurfauzi.invoicing.common.exception;

import io.github.dimasnurfauzi.invoicing.ai.exception.AiInvalidOutputException;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiNotConfiguredException;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiRefusedException;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiTimeoutException;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiUnavailableException;
import io.github.dimasnurfauzi.invoicing.auth.exception.InvalidCredentialsException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * RFC 9457 problem responses. Validation errors (400) come from {@link
 * ResponseEntityExceptionHandler}; feature-specific errors are mapped here.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  @ExceptionHandler(BadRequestException.class)
  ProblemDetail handleBadRequest(BadRequestException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  @ExceptionHandler(ConflictException.class)
  ProblemDetail handleConflict(ConflictException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  @ExceptionHandler(ForbiddenException.class)
  ProblemDetail handleForbidden(ForbiddenException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
  }

  @ExceptionHandler(NotFoundException.class)
  ProblemDetail handleNotFound(NotFoundException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
  }

  @ExceptionHandler(InvalidCredentialsException.class)
  ProblemDetail handleInvalidCredentials(InvalidCredentialsException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, e.getMessage());
  }

  @ExceptionHandler({AiNotConfiguredException.class, AiUnavailableException.class})
  ProblemDetail handleAiUnavailable(RuntimeException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
  }

  @ExceptionHandler(AiTimeoutException.class)
  ProblemDetail handleAiTimeout(AiTimeoutException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
  }

  @ExceptionHandler(AiRefusedException.class)
  ProblemDetail handleAiRefused(AiRefusedException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
  }

  @ExceptionHandler(AiInvalidOutputException.class)
  ProblemDetail handleAiInvalidOutput(AiInvalidOutputException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
  }
}
