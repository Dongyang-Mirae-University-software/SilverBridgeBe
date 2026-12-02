package kr.silverbridge.main.domain.chat.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import kr.silverbridge.main.domain.chat.config.ChatRelayProperties;
import kr.silverbridge.main.global.exception.CustomException;
import kr.silverbridge.main.global.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AI 서버 챗 REST 클라이언트(백엔드 중계용, 2026-10-07).
 *
 * <p>AI 키는 {@code X-API-Key} 헤더로만 보낸다. <b>의료 상담 내용은 민감 정보</b>라 요청·응답 본문은 로그에 남기지
 * 않는다 - 로그에는 호출 종류·상태 코드·예외 클래스명까지만. AI의 오류 본문·문구도 읽어 내리지 않고 상태 코드로만
 * 판단한다(고정 문구만 응답). 리다이렉트는 따라가지 않고(키 헤더 유출 방지), 호출 전체 시간 제한을 둔다 -
 * 마감이 되면 연결을 끊는다(영상 중계의 {@code AiStreamClient}와 같은 방식, 챗 전용 값).</p>
 */
@Slf4j
@Component
public class AiChatClient {

    private static final String API_KEY_HEADER = "X-API-Key";
    private static final String CHAT_PATH = "/api/v1/chat";
    private static final String RESERVATION_CREDENTIAL_PATH = "/api/v1/reservation-credentials";
    /** 집계 응답 상한 - 숫자와 날짜별 31줄뿐이라 수 KB다. 넘치면 응답 형식 이상으로 본다. */
    private static final int MAX_STATS_BYTES = 64 * 1024;

    private final ChatRelayProperties properties;
    private final ObjectMapper objectMapper;
    /**
     * 호출 마감(연결 끊기) 전용 스레드(2026-10-22, 약 봉투 OCR 점검 L-4와 같은 조치). 공용 스케줄러 풀(3)을 쓰면 복약 Planner 등이
     * 밀릴 때 마감이 늦어져 챗 요청 스레드를 130초 넘게 붙든다. 빈으로 등록하지 않는다 -
     * 실행기·스케줄러 빈은 Boot가 타입으로 골라 쓰는 곳(STOMP 채널 실행기 등)에 끌려갈 수 있다(2026-12-02, {@code ScheduledTasksScheduler} 참고). 마감 작업은 {@code disconnect()} 한 번이라
     * 동시 호출(전송 10 + 기록 조회·탈퇴 삭제)에도 2스레드면 충분하다.
     */
    private final ScheduledExecutorService deadlineExecutor;

    public AiChatClient(ChatRelayProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        AtomicInteger seq = new AtomicInteger();
        this.deadlineExecutor = Executors.newScheduledThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "chat-relay-deadline-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    @PreDestroy
    void shutdown() {
        deadlineExecutor.shutdownNow();
    }

    /** 챗 전송. AI 응답의 {@code data}를 돌려준다. */
    public JsonNode send(byte[] requestBody) {
        AiResponse response = call("chat", "POST", chatUri(), requestBody,
                properties.getCallTimeout(), properties.getMaxReplyBytes());
        if (response.status() == 400 || response.status() == 422) {
            throw new CustomException(ErrorCode.CHAT_INVALID_REQUEST);
        }
        return dataOf(response, "chat");
    }

    /** 본인 기록 목록. {@code userId}는 호출부가 토큰에서 꺼낸 값이다. */
    public JsonNode logs(String userId) {
        AiResponse response = call("logs", "GET",
                logsUri(userId), null,
                properties.getLogsCallTimeout(), properties.getMaxLogsBytes());
        return dataOf(response, "logs");
    }

    /** 본인 기록 상세. 없거나 남의 기록이면 빈 값(AI가 둘을 구분하지 않고 404로 답한다). */
    public Optional<JsonNode> logDetail(String userId, long chatId) {
        AiResponse response = call("log-detail", "GET",
                logDetailUri(userId, chatId), null,
                properties.getLogsCallTimeout(), properties.getMaxReplyBytes());
        if (response.status() == 404) {
            return Optional.empty();
        }
        return Optional.of(dataOf(response, "log-detail"));
    }

    /**
     * 상담 전체 집계(관리자 AI 통계용, 2026-10-28). AI의 {@code GET /api/v1/chat/stats?from=&to=} - 개수만 오고 원문·userId는 없다.
     * 기간은 호출부가 먼저 검증한다. 그래서 AI가 400·404·422를 주면 계약이 어긋난 것(옛 AI 서버 등)으로 보고 503이다.
     */
    public JsonNode stats(LocalDate from, LocalDate to) {
        URI uri = base(CHAT_PATH + "/stats").queryParam("from", from).queryParam("to", to).build().encode().toUri();
        AiResponse response = call("stats", "GET", uri, null, properties.getStatsCallTimeout(), MAX_STATS_BYTES);
        if (response.status() != 200) {
            log.warn("[CHAT-RELAY] AI 집계 응답 이상: status={}", response.status());
            throw new CustomException(ErrorCode.CHAT_UNAVAILABLE);
        }
        return dataOf(response, "stats");
    }

    /**
     * 회원의 상담 기록 전체 삭제(회원 탈퇴 정리용, 2026-10-09). AI의 {@code DELETE /api/v1/chat/logs?userId=}.
     * 성공하면 돌아오고, 실패(미설정·통신 오류·4xx/5xx·시간 초과)는 {@link CustomException}이다 - 호출부(탈퇴 리스너)가 삼킨다.
     * 400·404·422도 성공으로 보지 않는다(옛 AI 서버는 이 경로가 없어 405/404가 오는데 "지웠다"고 믿으면 안 된다).
     */
    public void deleteLogs(String userId) {
        deleteByUser("logs-delete", logsUri(userId));
    }

    /**
     * 회원의 예약 API 키 삭제(회원 탈퇴 정리용, 2026-10-09). AI의 {@code DELETE /api/v1/reservation-credentials?userId=}.
     * 성공 기준과 실패 처리는 {@link #deleteLogs}와 같다. 키 값은 요청·응답·로그 어디에도 싣지 않는다.
     */
    public void deleteReservationCredential(String userId) {
        deleteByUser("reservation-credential-delete",
                base(RESERVATION_CREDENTIAL_PATH).queryParam("userId", "{userId}").encode().buildAndExpand(userId).toUri());
    }

    /**
     * 보호자가 그 피보호자를 대신해 상담한 기록만 삭제(연결 종료 정리용, 2026-10 전체 점검 L-13). AI의
     * {@code DELETE /api/v1/chat/logs/proxy?guardianId=&wardId=}. 보호자 본인 상담 기록은 남는다. 성공 기준은 {@link #deleteLogs}와 같다.
     */
    public void deleteProxyLogs(String guardianId, String wardId) {
        deleteByUser("proxy-logs-delete", base(CHAT_PATH + "/logs/proxy")
                .queryParam("guardianId", "{guardianId}").queryParam("wardId", "{wardId}")
                .encode().buildAndExpand(guardianId, wardId).toUri());
    }

    private void deleteByUser(String call, URI uri) {
        AiResponse response = call(call, "DELETE", uri, null,
                properties.getLogsCallTimeout(), properties.getMaxLogsBytes());
        if (response.status() != 200) {
            log.warn("[CHAT-RELAY] AI 회원 데이터 삭제 응답 이상: call={}, status={}", call, response.status());
            throw new CustomException(ErrorCode.CHAT_UNAVAILABLE);
        }
    }

    private JsonNode dataOf(AiResponse response, String call) {
        try {
            JsonNode data = objectMapper.readTree(response.body()).path("data");
            if (data.isMissingNode() || data.isNull()) {
                log.warn("[CHAT-RELAY] AI 응답에 data 없음: call={}", call);
                throw new CustomException(ErrorCode.CHAT_UNAVAILABLE);
            }
            return data;
        } catch (IOException e) {
            log.warn("[CHAT-RELAY] AI 응답 해석 실패: call={}, error={}", call, e.getClass().getSimpleName());
            throw new CustomException(ErrorCode.CHAT_UNAVAILABLE);
        }
    }

    /**
     * 공통 호출 - 2xx면 본문을 돌려주고, 400·404·422는 상태 그대로 돌려 호출부가 판단하며, 그 밖은 503이다.
     * 연결·헤더 대기·본문 수신 <b>전체</b>를 {@code callTimeout} 안에 끝낸다(마감 시 504).
     */
    private AiResponse call(String call, String method, URI uri, byte[] body, Duration callTimeout, int maxBytes) {
        requireApiKey();
        HttpURLConnection connection = null;
        ScheduledFuture<?> deadline = null;
        AtomicBoolean timedOut = new AtomicBoolean();
        long deadlineNanos = System.nanoTime() + callTimeout.toNanos();
        try {
            connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setRequestMethod(method);
            connection.setConnectTimeout((int) properties.getConnectTimeout().toMillis());
            connection.setReadTimeout((int) callTimeout.toMillis());
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty(API_KEY_HEADER, properties.getApiKey());
            connection.setRequestProperty("Accept", "application/json");
            HttpURLConnection target = connection;
            deadline = deadlineExecutor.schedule(() -> {
                timedOut.set(true);
                target.disconnect();
            }, callTimeout.toMillis(), TimeUnit.MILLISECONDS);

            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(body);
                }
            }

            int status = connection.getResponseCode();
            if (timedOut.get()) {
                throw new IOException("call deadline reached");
            }
            if (status >= 200 && status < 300) {
                try (InputStream in = connection.getInputStream()) {
                    return new AiResponse(status, readBounded(in, maxBytes, deadlineNanos, timedOut, call));
                }
            }
            if (status == 400 || status == 404 || status == 422) {
                return new AiResponse(status, new byte[0]);
            }
            log.warn("[CHAT-RELAY] AI 응답 실패: call={}, status={}", call, status);
            throw new CustomException(ErrorCode.CHAT_UNAVAILABLE);
        } catch (IOException e) {
            if (timedOut.get()) {
                log.warn("[CHAT-RELAY] AI 호출 시간 초과: call={}, limit={}", call, callTimeout);
                throw new CustomException(ErrorCode.CHAT_TIMEOUT);
            }
            // 예외 원문에는 접속 주소가 섞일 수 있어 클래스명만 남긴다
            log.warn("[CHAT-RELAY] AI 호출 실패: call={}, error={}", call, e.getClass().getSimpleName());
            throw new CustomException(ErrorCode.CHAT_UNAVAILABLE);
        } catch (CustomException e) {
            throw e;
        } catch (RuntimeException e) {
            // 잘못된 주소(상대 주소·http 아닌 스킴)·종료 중 마감 예약 거절 등 설정·종료 상황(2026-10-28 점검 L-1·L-2).
            // 헤더 값 오류의 JDK 메시지에는 키 원문이 들어 있어, 공용 핸들러까지 올라가면 로그에 남는다 - 클래스명만 남기고 503.
            log.warn("[CHAT-RELAY] AI 호출 준비 실패: call={}, error={}", call, e.getClass().getSimpleName());
            throw new CustomException(ErrorCode.CHAT_UNAVAILABLE);
        } finally {
            if (deadline != null) {
                deadline.cancel(false);
            }
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** 덩어리마다 마감·크기를 확인하며 읽는다(마감이 지나면 EOF여도 잘린 본문으로 보고 실패시킨다). */
    private byte[] readBounded(InputStream in, int maxBytes, long deadlineNanos, AtomicBoolean timedOut, String call)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8 * 1024];
        while (true) {
            if (System.nanoTime() > deadlineNanos) {
                timedOut.set(true);
            }
            if (timedOut.get()) {
                throw new IOException("call deadline reached");
            }
            int read = in.read(buffer);
            if (read < 0) {
                break;
            }
            out.write(buffer, 0, read);
            if (out.size() > maxBytes) {
                log.warn("[CHAT-RELAY] AI 응답이 크기 상한을 넘음: call={}, max={}", call, maxBytes);
                throw new CustomException(ErrorCode.CHAT_UNAVAILABLE);
            }
        }
        if (timedOut.get() || System.nanoTime() > deadlineNanos) {
            timedOut.set(true);
            throw new IOException("call deadline reached");
        }
        return out.toByteArray();
    }

    private void requireApiKey() {
        if (!StringUtils.hasText(properties.getApiKey())) {
            log.warn("[CHAT-RELAY] AI_API_KEY 미설정 - 챗 중계 불가(.env.dev에 AI_API_KEY 주입 필요)");
            throw new CustomException(ErrorCode.CHAT_UNAVAILABLE);
        }
        if (properties.getApiKey().chars().anyMatch(ch -> ch < 0x20 || ch == 0x7f)) {
            // CRLF로 저장한 .env 등. 헤더에 실을 수 없는 값이라 원인만 고정 문구로 알린다(값은 남기지 않는다).
            log.warn("[CHAT-RELAY] AI_API_KEY에 줄바꿈 등 제어 문자가 있음 - .env.dev 줄 끝(CRLF)을 확인할 것");
            throw new CustomException(ErrorCode.CHAT_UNAVAILABLE);
        }
    }

    /** 변수 값은 엄격히 인코딩한다(사용자 ID·번호로 다른 AI 경로나 쿼리를 가리킬 수 없게). */
    private UriComponentsBuilder base(String path) {
        return UriComponentsBuilder.fromUriString(properties.getAiBaseUrl()).path(path);
    }

    private URI chatUri() {
        return base(CHAT_PATH).build().toUri();
    }

    private URI logsUri(String userId) {
        return base(CHAT_PATH + "/logs").queryParam("userId", "{userId}").encode().buildAndExpand(userId).toUri();
    }

    private URI logDetailUri(String userId, long chatId) {
        return base(CHAT_PATH + "/logs/{id}").queryParam("userId", "{userId}")
                .encode().buildAndExpand(chatId, userId).toUri();
    }

    /** AI 응답(상태 코드 + 상한 안에서 읽은 본문). 2xx가 아니면 본문은 비어 있다. */
    private record AiResponse(int status, byte[] body) {}
}
