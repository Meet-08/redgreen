package com.meet.redgreen.error;

import org.springframework.http.HttpStatus;

import java.util.List;

public sealed class AppException extends RuntimeException
        permits AppException.BadRequest, AppException.Unauthorized,
        AppException.ReauthRequired, AppException.Forbidden,
        AppException.NotFound, AppException.Conflict, AppException.Internal {

    private final HttpStatus status;
    private final String publicMessage;
    private final String code;

    private AppException(HttpStatus status, String publicMessage, String logMessage) {
        this(status, publicMessage, logMessage, null);
    }

    private AppException(HttpStatus status, String publicMessage, String logMessage, String code) {
        super(logMessage);
        this.status = status;
        this.publicMessage = publicMessage;
        this.code = code;
    }

    public static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new BadRequest(field + " is required");
        }
    }

    public static void oneOf(String value, List<String> allowed, String field) {
        if (value == null || !allowed.contains(value)) {
            throw new BadRequest(field + " must be one of " + String.join(", ", allowed));
        }
    }

    public HttpStatus status() {
        return status;
    }

    public String publicMessage() {
        return publicMessage;
    }

    public String code() {
        return code;
    }

    public static final class BadRequest extends AppException {
        public BadRequest(String msg) {
            super(HttpStatus.BAD_REQUEST, msg, msg);
        }
    }

    public static final class Unauthorized extends AppException {
        public Unauthorized() {
            super(HttpStatus.UNAUTHORIZED, "Please sign in to continue", "Unauthorized");
        }
    }

    public static final class ReauthRequired extends AppException {
        public static final String CODE = "GITHUB_REAUTH_REQUIRED";

        public ReauthRequired() {
            super(
                    HttpStatus.UNAUTHORIZED,
                    "Your GitHub session has expired. Please sign in again.",
                    "GitHub re-authentication required",
                    CODE
            );
        }
    }

    public static final class Forbidden extends AppException {
        public Forbidden() {
            super(HttpStatus.FORBIDDEN,
                    "You don't have permission to perform this action",
                    "Forbidden");
        }

        public Forbidden(String msg) {
            super(HttpStatus.FORBIDDEN, msg, msg);
        }
    }

    public static final class NotFound extends AppException {
        public NotFound(String item) {
            super(HttpStatus.NOT_FOUND, item + " not found", item + " not found");
        }
    }

    public static final class Conflict extends AppException {
        public Conflict(String msg) {
            super(HttpStatus.CONFLICT, msg, msg);
        }
    }

    public static final class Internal extends AppException {
        public Internal(String logMsg) {
            super(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong", logMsg);
        }
    }
}