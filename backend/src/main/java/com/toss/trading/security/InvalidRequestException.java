package com.toss.trading.security;

import org.springframework.http.HttpStatus;

/** 사용자에게 이유를 보여 줘도 되는 요청 오류 */
public class InvalidRequestException extends RuntimeException {

    private final HttpStatus status;

    public InvalidRequestException(String message) {
        this(HttpStatus.BAD_REQUEST, message);
    }

    public InvalidRequestException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
