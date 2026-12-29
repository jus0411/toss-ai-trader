package com.toss.trading.notification;

import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.util.HtmlUtils;

public final class SafeText {

    private SafeText() {}

    /** 이메일과 텔레그램 HTML에 넣을 외부 값의 태그를 무력화합니다. */
    public static String html(String value) {
        return value == null ? "" : HtmlUtils.htmlEscape(value, "UTF-8");
    }

    /** 예외 메시지에는 봇 토큰이 든 요청 주소가 포함될 수 있어 종류와 상태 코드만 남깁니다. */
    public static String error(Throwable e) {
        return e instanceof WebClientResponseException r
                ? "HTTP " + r.getStatusCode().value()
                : e.getClass().getSimpleName();
    }
}
