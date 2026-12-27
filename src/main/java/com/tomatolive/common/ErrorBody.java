package com.tomatolive.common;

import java.util.Map;

/** The single error format: {"error": {"code": "...", "message": "..."}} */
public final class ErrorBody {
    private ErrorBody() {}
    public static Map<String, Object> of(String code, String message) {
        return Map.of("error", Map.of("code", code, "message", message));
    }
}
