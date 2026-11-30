package kr.silverbridge.main.global.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 예외 원문 로그 금지 가드 (알림 이력 불변 규칙 ②, 2026-10-06 점검).
 *
 * <p>예외 메시지에는 입력 값·이메일·전화번호·기기 토큰·payload 가 섞일 수 있다. 아래 파일들은 점검에서 원문 로그를
 * 걷어낸 곳이라, 다시 {@code log.xxx(... e.getMessage() ...)} 형태로 돌아가면 실패시킨다. 새 파일을 같은 규칙에
 * 맞췄다면 목록에 더한다.</p>
 */
class LogRawExceptionGuardTest {

    private static final String BASE = "src/main/java/kr/silverbridge/main/";

    /** 로그 문 하나 안(세미콜론 전까지)에 getMessage() 가 들어간 경우. */
    private static final Pattern LOG_WITH_MESSAGE =
            Pattern.compile("log\\.(trace|debug|info|warn|error)\\([^;]*getMessage\\(\\)", Pattern.DOTALL);

    private static final List<String> GUARDED = List.of(
            "global/client/FileServerClient.java",
            "global/client/SmsSender.java",
            "global/websocket/WebSocketEventPublisher.java",
            "domain/auth/service/PasswordResetService.java",
            "domain/auth/oauth/KakaoOAuthClient.java",
            "domain/notification/service/AlimtalkSender.java",
            "domain/notification/channel/EmailNotificationChannel.java",
            "domain/notification/channel/EmailSendExecutor.java",
            "domain/notification/service/FcmService.java",
            "domain/notification/dispatch/NotificationDispatcher.java",
            "domain/sos/service/SosNotificationCooldown.java",
            "domain/sos/listener/SosNotificationListener.java",
            "domain/anomaly/service/AnomalyNotificationCooldown.java",
            "domain/anomaly/listener/AnomalyNotificationListener.java",
            "domain/chat/client/AiChatClient.java",
            "domain/chat/service/ChatRelayService.java",
            "domain/auth/service/TokenCleanupScheduler.java",
            // 챗봇 마이크 음성 인식(2026-11-04) - 음성·받아 적은 글자가 오가는 경로
            "domain/chat/client/AiSttClient.java",
            "domain/chat/service/ChatSttService.java",
            "domain/chat/listener/AiMemberDataPurgeListener.java",
            "domain/chat/listener/AiProxyChatLogPurgeListener.java",
            "domain/medication/client/AiMedicationOcrClient.java",
            "domain/medication/service/MedicationOcrService.java",
            "domain/medication/service/MedicationOcrSlots.java",
            "domain/admin/service/AdminCameraService.java",
            "domain/admin/client/AiServerHealthClient.java",
            "domain/hospital/client/ReservationAdminClient.java",
            "domain/admin/service/AdminAiChatStatsService.java",
            "domain/admin/service/AdminHospitalService.java",
            "global/exception/GlobalExceptionHandler.java",
            // 2026-10 전체 점검 M-3·L-2
            "global/jwt/JwtTokenProvider.java",
            "global/jwt/JwtAuthenticationFilter.java",
            "global/websocket/JwtHandshakeInterceptor.java",
            "domain/anomaly/service/AnomalyEventCooldown.java",
            "domain/anomaly/service/AnomalyReviewReminderService.java",
            // 안부 말벗(2026-11-04) - 대답 글·음성·받아 적은 글이 오가는 경로
            "domain/game/client/AiGameClient.java",
            "domain/game/service/GuardianGameService.java",
            "domain/game/listener/GameRecordPurgeListener.java",
            "domain/companion/client/AiCompanionClient.java",
            "domain/companion/client/CompanionAiStatusClient.java",
            "domain/companion/service/CompanionService.java",
            "domain/companion/service/CompanionAbandonScheduler.java",
            "domain/companion/service/CompanionPromptScheduler.java",
            "domain/companion/service/CompanionPurgeService.java",
            "domain/companion/listener/CompanionRiskNotificationListener.java",
            "domain/companion/listener/CompanionWithdrawalListener.java",
            // 안부 말벗 PR-B(2026-11-04)
            "domain/companion/listener/CompanionNoticeListener.java",
            "domain/companion/listener/CompanionRiskPatternListener.java",
            "domain/companion/service/CompanionTranscriptService.java",
            "domain/companion/service/CompanionTranscriptRetentionScheduler.java",
            "domain/companion/service/CompanionTurnRecorder.java",
            "domain/companion/service/CompanionGuardianService.java",
            "domain/companion/service/CompanionStatsService.java",
            // 종료 순서(2026-11-22 점검 T-4) - 수신기는 접속 실패·전송 오류·전송 실패·종료 중 오류 4곳을 걷어낸 뒤 등록.
            // 메시지 처리 실패의 스택 로그(log.error(..., e))는 의도적으로 남겼다(AI 프레임, 개인 정보 없음).
            "global/config/UrgentNotificationDrainLifecycle.java",
            "global/config/AsyncConfig.java",
            "domain/anomaly/client/AiLiveStreamSubscriber.java",
            // 2026-11-28 전체 점검 M-11 - 예외 객체(스택)를 넘기는 허용 위치(STACK_LOG_ALLOWED)도 메시지 원문은 남기지 않는다
            "domain/auth/listener/UserAccountEventListener.java",
            "domain/connection/listener/UserWithdrawalConnectionListener.java",
            "domain/medication/listener/MedicationWithdrawalListener.java",
            "domain/notification/listener/UserWithdrawalFcmListener.java",
            "domain/anomaly/service/AnomalyReviewReminderScheduler.java",
            "domain/auth/service/AccessLogRetentionScheduler.java",
            "domain/medication/service/MedicationReminderScheduler.java",
            "domain/notification/service/FcmTokenCleanupScheduler.java",
            "domain/notification/service/NotificationLogCleanupScheduler.java",
            "domain/sos/service/SosAnonymizeScheduler.java",
            "domain/user/service/WithdrawnUserPurgeScheduler.java",
            "global/audit/AdminAuditLogRetentionScheduler.java",
            "domain/admin/service/AdminUserService.java",
            "domain/user/controller/UserController.java",
            "domain/medication/service/MedicationMissedAlertService.java",
            "domain/medication/service/MedicationReminderService.java");

    /** 로그 문 하나의 마지막 인자가 이름 하나(예외 객체 후보)인 경우. 그 이름이 같은 파일의 catch 변수일 때만 센다. */
    private static final Pattern LOG_WITH_TRAILING_NAME =
            Pattern.compile("log\\.(trace|debug|info|warn|error)\\([^;]*?,\\s*(\\w+)\\)\\s*;", Pattern.DOTALL);
    private static final Pattern CATCH_VARIABLE =
            Pattern.compile("catch\\s*\\(\\s*(?:final\\s+)?[\\w.|\\s]+?\\s+(\\w+)\\s*\\)");

    private static final String INTERNAL = "내부 DB·로직 오류 진단용 - 알림 본문·수신처·이메일을 다루지 않음";
    private static final String DISPATCH = "발송 루프의 수신자 격리 - 채널·설정·수신자 예외는 디스패처가 안에서 막아 "
            + "밖으로 오는 것은 내부 DB·로직 오류뿐(본문·수신처는 로그 인자에 없음)";

    /**
     * 예외 객체(스택)를 로그로 넘겨도 되는 파일과 그 이유 (2026-12-01, 2026-11-28 전체 점검 M-11).
     *
     * <p>정책(domain-security-policy "운영 설정")이 허용한 범주 - 스케줄러·리스너의 {@code log.error("...", e)} -
     * 를 목록으로 고정한다. 여기에 없는 파일이 예외 객체를 로그로 넘기면 실패한다. 새로 넣으려면 그 예외의 메시지에
     * 입력 값·토큰·전화번호·이메일·알림 본문이 섞일 수 없는지 확인하고 이유를 적는다. 섞일 수 있으면 클래스명만 남길 것.</p>
     */
    private static final Map<String, String> STACK_LOG_ALLOWED = Map.ofEntries(
            // 탈퇴·계정 이벤트 리스너 - best-effort 정리, purge CASCADE가 최종 회수
            Map.entry("domain/auth/listener/UserAccountEventListener.java", INTERNAL),
            Map.entry("domain/connection/listener/UserWithdrawalConnectionListener.java", INTERNAL),
            Map.entry("domain/medication/listener/MedicationWithdrawalListener.java", INTERNAL),
            Map.entry("domain/notification/listener/UserWithdrawalFcmListener.java", INTERNAL),
            // 스케줄러 - 실패 시 다음 주기 재시도
            Map.entry("domain/anomaly/service/AnomalyReviewReminderScheduler.java", INTERNAL),
            Map.entry("domain/auth/service/AccessLogRetentionScheduler.java", INTERNAL),
            Map.entry("domain/medication/service/MedicationReminderScheduler.java", INTERNAL),
            Map.entry("domain/notification/service/FcmTokenCleanupScheduler.java", INTERNAL),
            Map.entry("domain/notification/service/NotificationLogCleanupScheduler.java", INTERNAL),
            Map.entry("domain/sos/service/SosAnonymizeScheduler.java", INTERNAL),
            Map.entry("domain/user/service/WithdrawnUserPurgeScheduler.java", INTERNAL),
            Map.entry("global/audit/AdminAuditLogRetentionScheduler.java", INTERNAL),
            // 영구 삭제 재시도 실패 - 스윕이 회수
            Map.entry("domain/admin/service/AdminUserService.java", INTERNAL),
            Map.entry("domain/user/controller/UserController.java", INTERNAL),
            // 발송 루프 (SosNotificationListener는 L-S2-6에서 스택을 남기기로 정함)
            Map.entry("domain/medication/service/MedicationMissedAlertService.java", DISPATCH),
            Map.entry("domain/medication/service/MedicationReminderService.java", DISPATCH),
            Map.entry("domain/sos/listener/SosNotificationListener.java", DISPATCH),
            // AI 프레임 처리 실패 1곳(개인 정보 없음, 2026-11-22 T-4)
            // (GlobalExceptionHandler의 UnhandledException 스택은 catch 변수가 아니라 처리기 매개변수라 이 검사 대상이 아니다)
            Map.entry("domain/anomaly/client/AiLiveStreamSubscriber.java", "AI 프레임 처리 실패 - 개인 정보 없음"));

    @Test
    void exception_objects_are_logged_only_in_allowed_files() throws IOException {
        Set<String> logging = new TreeSet<>();
        try (Stream<Path> files = Files.walk(Path.of(BASE))) {
            for (Path path : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (logsCaughtException(Files.readString(path))) {
                    logging.add(Path.of(BASE).relativize(path).toString().replace('\\', '/'));
                }
            }
        }
        assertThat(logging)
                .as("예외 객체(스택)를 로그로 넘기는데 허용 목록에 없는 파일 - 클래스명만 남기거나, 안전하면 이유와 함께 목록에 더할 것")
                .isSubsetOf(STACK_LOG_ALLOWED.keySet());
        assertThat(STACK_LOG_ALLOWED.keySet())
                .as("허용 목록에 있지만 더는 예외 객체를 로그로 넘기지 않는 파일 - 목록에서 뺄 것")
                .isSubsetOf(logging);
    }

    private static boolean logsCaughtException(String source) {
        Set<String> caught = new HashSet<>();
        Matcher catches = CATCH_VARIABLE.matcher(source);
        while (catches.find()) {
            caught.add(catches.group(1));
        }
        Matcher logs = LOG_WITH_TRAILING_NAME.matcher(source);
        while (logs.find()) {
            if (caught.contains(logs.group(2))) {
                return true;
            }
        }
        return false;
    }

    @Test
    void guarded_files_do_not_log_exception_messages() throws IOException {
        List<String> violations = new ArrayList<>();
        for (String file : GUARDED) {
            String source = Files.readString(Path.of(BASE + file));
            if (LOG_WITH_MESSAGE.matcher(source).find()) {
                violations.add(file);
            }
        }
        assertThat(violations)
                .as("예외 메시지(getMessage)를 로그에 남기는 파일 - 클래스명·고정 코드만 남길 것")
                .isEmpty();
    }

    @Test
    void anomaly_review_reminder_does_not_log_exception_object() throws IOException {
        String source = Files.readString(Path.of(BASE + "domain/anomaly/service/AnomalyReviewReminderService.java"));
        // dispatch 경로라 예외 메시지에 수신처·본문이 섞일 수 있다 - 스택째 남기지 않는다(2026-10 점검 M-3).
        assertThat(source).doesNotContain(", e);");
    }

    @Test
    void dispatcher_does_not_log_exception_object_with_stack() throws IOException {
        String source = Files.readString(Path.of(BASE + "domain/notification/dispatch/NotificationDispatcher.java"));
        // 채널 예외 객체를 통째로 넘기면 스택과 메시지(토큰·번호)가 로그에 남는다.
        assertThat(source).doesNotContain("channelType, e)");
    }

    @Test
    void global_exception_handler_does_not_log_user_supplied_values() throws IOException {
        String source = Files.readString(Path.of(BASE + "global/exception/GlobalExceptionHandler.java"));
        // 요청 바디·파라미터 값이 섞이는 세 예외는 메시지를 로그에 남기지 않는다.
        assertThat(source)
                .doesNotContain("HttpMessageNotReadableException: {}\", e.getMessage()")
                .doesNotContain("MethodArgumentTypeMismatchException: {}\", e.getMessage()")
                .doesNotContain("getMostSpecificCause().getMessage()");
    }
}
