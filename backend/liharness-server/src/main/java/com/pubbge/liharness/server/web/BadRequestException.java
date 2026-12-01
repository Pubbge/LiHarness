package com.pubbge.liharness.server.web;

/** 请求本身不合法，例如缺少必填字段。映射为 400。 */
final class BadRequestException extends RuntimeException {

    BadRequestException(String message) {
        super(message);
    }
}
