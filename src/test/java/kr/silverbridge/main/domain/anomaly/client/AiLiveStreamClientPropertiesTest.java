package kr.silverbridge.main.domain.anomaly.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AI WS 클라이언트 설정의 타입(2026-12-02 #534 점검 L-1). Tomcat 은 접속 제한을 String 으로, 블로킹 전송 제한을 Long 으로만 읽는다 -
 * 전송 제한을 String·Integer 로 넣으면 오류 없이 무시되고 기본 20초가 적용돼 AI 수신 전용 스레드가 그만큼 묶일 수 있다.
 */
class AiLiveStreamClientPropertiesTest {

    @Test
    @DisplayName("블로킹 전송 제한은 Long 5초, 접속 제한은 String 5초")
    void propertyTypes() {
        Map<String, Object> properties = AiLiveStreamSubscriber.clientUserProperties();

        assertThat(properties.get("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT")).isInstanceOf(Long.class).isEqualTo(5_000L);
        assertThat(properties.get("org.apache.tomcat.websocket.IO_TIMEOUT_MS")).isInstanceOf(String.class).isEqualTo("5000");
    }
}
