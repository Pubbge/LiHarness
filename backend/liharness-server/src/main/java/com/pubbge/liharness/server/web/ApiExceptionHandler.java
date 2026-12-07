package com.pubbge.liharness.server.web;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ChatException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/** 把内核抛出的异常映射成 HTTP 状态码，响应体为 {@code {"message": "..."}}，前端原样展示。 */
@RestControllerAdvice
class ApiExceptionHandler {

    @ExceptionHandler(BadRequestException.class)
    ResponseEntity<Map<String, String>> badRequest(BadRequestException e) {
        return body(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /** 引用的会话、回合、Agent、插件不存在。 */
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> notFound(IllegalArgumentException e) {
        return body(HttpStatus.NOT_FOUND, e.getMessage());
    }

    /** 状态冲突，例如会话已有进行中的回合。 */
    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> conflict(IllegalStateException e) {
        return body(HttpStatus.CONFLICT, e.getMessage());
    }

    /** 配置缺失或错误，例如模型没有 API Key。 */
    @ExceptionHandler(ConfigurationException.class)
    ResponseEntity<Map<String, String>> configuration(ConfigurationException e) {
        return body(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
    }

    /** 测试连接等直接调用模型的接口失败。 */
    @ExceptionHandler(ChatException.class)
    ResponseEntity<Map<String, String>> model(ChatException e) {
        return body(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    /** 上传的文件超过 application.yaml 里 spring.servlet.multipart 的上限。 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Map<String, String>> tooLarge(MaxUploadSizeExceededException e) {
        return body(HttpStatus.PAYLOAD_TOO_LARGE, "文件太大：单个文件不能超过 300 MB，一次上传合计不能超过 600 MB");
    }

    private static ResponseEntity<Map<String, String>> body(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message == null ? status.getReasonPhrase() : message));
    }
}
