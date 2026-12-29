package com.inshot.hx.myhelper.common.exception;

import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.core.exc.UnexpectedEndOfInputException;
import tools.jackson.databind.exc.MismatchedInputException;

import java.util.stream.Collectors;

/** 仅提取诊断信息，原始异常消息和校验失败的值可能包含密码或聊天正文。 */
final class MvcErrorLog {
    private MvcErrorLog() {}

    static String reason(Exception exception, String fallback) {
        return switch (exception) {
            case MissingServletRequestParameterException e ->
                    (e.isMissingAfterConversion() ? "请求参数转换后为空：" : "缺少请求参数：") + e.getParameterName();
            case MissingServletRequestPartException e -> "缺少 multipart 字段：" + e.getRequestPartName();
            case MissingRequestHeaderException e -> "缺少请求头：" + e.getHeaderName();
            case MethodArgumentTypeMismatchException e -> "请求参数类型不匹配：" + e.getName()
                    + expectedType(e.getRequiredType());
            case MethodArgumentNotValidException e -> "参数校验失败：" + e.getBindingResult().getAllErrors().stream()
                    .map(error -> (error instanceof FieldError field ? field.getField() : error.getObjectName())
                            + "(" + error.getCode() + ")")
                    .distinct().collect(Collectors.joining("；"));
            case HttpMessageNotReadableException e -> bodyReason(e);
            case HttpRequestMethodNotSupportedException e when e.getSupportedHttpMethods() != null ->
                    fallback + "，支持的方法=" + e.getSupportedHttpMethods();
            case HttpMediaTypeException e when !e.getSupportedMediaTypes().isEmpty() ->
                    fallback + "，支持的类型=" + e.getSupportedMediaTypes();
            default -> fallback;
        };
    }

    private static String bodyReason(HttpMessageNotReadableException exception) {
        if (!(exception.getCause() instanceof JacksonException json)) {
            return exception.getCause() == null ? "缺少请求体或请求体为 null"
                    : "请求体读取失败，原因=" + exception.getCause().getClass().getSimpleName();
        }

        var reason = new StringBuilder(switch (json) {
            case MismatchedInputException e -> "JSON 类型或格式不匹配" + expectedType(e.getTargetType());
            case UnexpectedEndOfInputException e -> "JSON 解析失败，请求体意外结束";
            case StreamReadException e -> "JSON 解析失败，" + syntaxReason(e.getOriginalMessage());
            default -> "JSON 解析失败，原因=" + json.getClass().getSimpleName();
        });
        String path = fieldPath(json);
        if (!path.isEmpty()) reason.append("，字段=").append(path);
        var location = json.getLocation();
        if (location != null && location.getLineNr() > 0) {
            reason.append("，行=").append(location.getLineNr()).append("，列=").append(location.getColumnNr());
        }
        return reason.toString();
    }

    // Jackson 的语法错误消息可能带有原文，只匹配已知前缀，不输出消息本身。
    private static String syntaxReason(String message) {
        if (message == null) return "JSON 语法错误";
        if (message.startsWith("Unrecognized token")) return "无法识别的 JSON 标记";
        if (message.startsWith("Unexpected character")) return "出现非预期字符";
        if (message.startsWith("Unrecognized character escape")) return "无效的转义字符";
        return "JSON 语法错误";
    }

    private static String fieldPath(JacksonException json) {
        var path = new StringBuilder();
        for (var ref : json.getPath()) {
            if (ref.getIndex() >= 0) {
                path.append('[').append(ref.getIndex()).append(']');
            } else if (ref.getPropertyName() != null && ref.getPropertyName().matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}")) {
                if (!path.isEmpty()) path.append('.');
                path.append(ref.getPropertyName());
            }
        }
        return path.toString();
    }

    private static String expectedType(Class<?> type) {
        return type == null ? "" : "，期望类型=" + type.getSimpleName();
    }
}
