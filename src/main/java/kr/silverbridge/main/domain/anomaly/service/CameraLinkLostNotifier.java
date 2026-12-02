package kr.silverbridge.main.domain.anomaly.service;

import kr.silverbridge.main.global.util.ElderName;
import kr.silverbridge.main.domain.anomaly.config.AnomalyProperties;
import kr.silverbridge.main.domain.camera.dto.CameraOwner;
import kr.silverbridge.main.domain.camera.service.CameraService;
import kr.silverbridge.main.domain.connection.service.ConnectionService;
import kr.silverbridge.main.domain.notification.channel.NotificationContent;
import kr.silverbridge.main.domain.notification.service.GuardianNotificationPreferenceService;
import kr.silverbridge.main.domain.notification.dispatch.NotificationDispatcher;
import kr.silverbridge.main.domain.notification.dispatch.NotificationType;
import kr.silverbridge.main.domain.notification.entity.NotificationLogResult;
import kr.silverbridge.main.domain.user.repository.UserRepository;
import kr.silverbridge.main.global.config.SchedulingConfig;
import kr.silverbridge.main.global.enums.Status;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledFuture;

/**
 * AI 연결 끊김 뒤 돌아오지 않은 카메라를 보호자에게 알린다(2026-10-16).
 *
 * <p>AI 서버가 재시작되면 우리 구독이 사라지고, 재접속 뒤 목록에 없는 카메라는 감시가 멈춘 채다. 유예
 * ({@code grace-seconds}) 안에 송출이 복구되어 다시 구독되면 보내지 않는다 - 대부분 이 안에 돌아온다.</p>
 *
 * <ul>
 *   <li>수신자는 <b>ACTIVE 보호자 중 이 안내를 끄지 않은 사람</b>이다(피보호자 본인은 기기 앞에 있는 사람이 아닐 수 있어 보호자가 안내받아 조치한다).</li>
 *   <li>카메라당 쿨다운(기본 6시간)은 Redis. 확인에 실패하면 <b>보내지 않는다</b>(fail-closed) - 위험 알림이 아니라
 *       확인 요청이라 장애 중 반복 발송이 더 해롭다.</li>
 *   <li>발송은 {@code notificationExecutor}에서 한다(스케줄러 스레드가 FCM 응답을 기다리지 않는다).</li>
 *   <li>로그에는 sessionId·건수·예외 클래스명만 남긴다.</li>
 * </ul>
 */
@Slf4j
@Component
public class CameraLinkLostNotifier {

    private static final String KEY_PREFIX = "camera:link-lost-notify:";
    private static final String FALLBACK_WARD_NAME = ElderName.FALLBACK;
    private static final String FALLBACK_LOCATION = "등록된 카메라";

    private final AnomalyProperties properties;
    private final TaskScheduler taskScheduler;
    private final Executor executor;
    private final CameraService cameraService;
    private final ConnectionService connectionService;
    private final UserRepository userRepository;
    private final NotificationDispatcher dispatcher;
    private final StringRedisTemplate redisTemplate;
    private final GuardianNotificationPreferenceService preferenceService;

    /** 유예 중인 세션. 복구되면 {@link #onRecovered}가 지우고, 작업이 실행될 때 남아 있어야만 발송한다. */
    private final Map<String, ScheduledFuture<?>> pending = new ConcurrentHashMap<>();

    public CameraLinkLostNotifier(AnomalyProperties properties,
                                  @Qualifier(SchedulingConfig.TASK_SCHEDULER) TaskScheduler taskScheduler,
                                  @Qualifier("notificationExecutor") Executor executor,
                                  CameraService cameraService,
                                  ConnectionService connectionService,
                                  UserRepository userRepository,
                                  NotificationDispatcher dispatcher,
                                  StringRedisTemplate redisTemplate,
                                  GuardianNotificationPreferenceService preferenceService) {
        this.properties = properties;
        this.taskScheduler = taskScheduler;
        this.executor = executor;
        this.cameraService = cameraService;
        this.connectionService = connectionService;
        this.userRepository = userRepository;
        this.dispatcher = dispatcher;
        this.redisTemplate = redisTemplate;
        this.preferenceService = preferenceService;
    }

    /** 재접속 뒤 목록에서 사라진 등록 카메라 세션들. 유예 뒤에도 돌아오지 않으면 알린다. */
    public void onLost(Collection<String> sessionIds) {
        if (!properties.getLinkLostNotify().isEnabled() || sessionIds.isEmpty()) {
            return;
        }
        Duration grace = Duration.ofSeconds(Math.max(0, properties.getLinkLostNotify().getGraceSeconds()));
        try {
            for (String sessionId : sessionIds) {
                pending.computeIfAbsent(sessionId, id ->
                        taskScheduler.schedule(() -> notifyIfStillLost(id), Instant.now().plus(grace)));
            }
        } catch (TaskRejectedException e) {
            // 종료 중 - 스케줄러가 새 예약을 받지 않는다(유예 중이던 안내도 종료 신호 때 취소된다, M-10·S-2)
            log.info("[CAMERA-LINK-LOST] 안내 예약 생략 - 종료 중");
        }
    }

    /** 세션이 다시 구독됐다 - 유예 중이던 알림을 취소한다. */
    public void onRecovered(String sessionId) {
        ScheduledFuture<?> future = pending.remove(sessionId);
        if (future != null) {
            future.cancel(false);
        }
    }

    /** AI 연결이 다시 끊겼다 - 상태를 알 수 없으므로 유예 중인 알림을 모두 취소한다(재접속 뒤 다시 판단한다). */
    public void cancelAll() {
        for (String sessionId : List.copyOf(pending.keySet())) {
            onRecovered(sessionId);
        }
    }

    // 스케줄러 스레드에서 호출 - 남아 있을 때만(복구·취소되면 제거돼 있다) 발송을 풀로 넘긴다.
    private void notifyIfStillLost(String sessionId) {
        if (pending.remove(sessionId) == null) {
            return;
        }
        try {
            executor.execute(() -> send(sessionId));
        } catch (RuntimeException e) {
            log.warn("[CAMERA-LINK-LOST-REJECTED] 발송 작업을 넘기지 못함: sessionId={}, error={}",
                    sessionId, e.getClass().getSimpleName());
        }
    }

    void send(String sessionId) {
        try {
            Optional<CameraOwner> owner = cameraService.findOwnerBySessionId(sessionId);
            if (owner.isEmpty()) {
                return;   // 그 사이 카메라가 삭제됐다
            }
            String wardId = owner.get().wardId();
            List<String> guardianIds = receivers(wardId);
            if (guardianIds.isEmpty()) {
                return;   // 알릴 사람이 없으면(전원이 끔 포함) 쿨다운도 쓰지 않는다
            }
            if (!acquireCooldown(sessionId)) {
                return;
            }
            NotificationContent content = content(wardId, owner.get().label());
            int delivered = 0;
            boolean failed = false;
            for (String guardianId : guardianIds) {
                try {
                    NotificationLogResult result =
                            dispatcher.dispatch(guardianId, wardId, NotificationType.CAMERA_LINK_LOST, content);
                    if (result != null && result.isDelivered()) {
                        delivered++;
                    } else if (result == NotificationLogResult.FAILED) {
                        failed = true;
                    }
                } catch (RuntimeException e) {
                    failed = true;
                    log.warn("[CAMERA-LINK-LOST-FAILED] 발송 실패: sessionId={}, error={}",
                            sessionId, e.getClass().getSimpleName());
                }
            }
            // 아무에게도 전달되지 않았고 실패가 있었으면 쿨다운을 푼다 - 남겨 두면 6시간 동안 다음 끊김을 알릴 기회가 없다
            // (2026-11-02 #425 영향 범위 점검 L-4, SOS·이상감지와 같은 판단). 정지 계정 차단·채널 꺼 둠(NOT_SENT)뿐이면
            // 다시 보내도 막히므로 유지한다.
            if (delivered == 0 && failed) {
                releaseCooldown(sessionId);
            }
            log.info("[CAMERA-LINK-LOST] 보호자 안내 발송: sessionId={}, 대상={}명, 전달={}명",
                    sessionId, guardianIds.size(), delivered);
        } catch (RuntimeException e) {
            log.warn("[CAMERA-LINK-LOST-FAILED] 처리 실패: sessionId={}, error={}",
                    sessionId, e.getClass().getSimpleName());
        }
    }

    // ACTIVE 보호자 중 이 안내를 끈 사람을 뺀다. 설정 조회가 실패하면 모두에게 보낸다(끈 사람에게 한 번 더 가는 쪽이 낫다).
    // 계정이 이용 중이 아닌(이용 제한·탈퇴 진행) 보호자는 디스패처가 막는다 - 대상으로 세면 받을 사람 없이 쿨다운(6시간)만
    // 잡혀, 그사이 새로 연결된 보호자가 다음 끊김을 안내받지 못한다(2026-11-21 최종 점검 L-5, 이상감지 재촉 L-12와 같은 기준).
    // 계정 상태 조회가 실패하면 예외가 send()의 처리 실패로 올라가 쿨다운을 쓰지 않는다. 디스패처 차단은 그대로 둔다(2중 방어).
    private List<String> receivers(String wardId) {
        List<String> connected = connectionService.getActiveGuardianIds(wardId);
        if (connected.isEmpty()) {
            return connected;
        }
        Set<String> usable = new HashSet<>(userRepository.findIdsByIdInAndStatus(connected, Status.ACTIVE));
        List<String> guardianIds = connected.stream().filter(usable::contains).toList();
        if (guardianIds.isEmpty()) {
            return guardianIds;
        }
        try {
            Set<String> disabled = preferenceService.cameraLinkLostDisabledGuardians();
            return guardianIds.stream().filter(id -> !disabled.contains(id)).toList();
        } catch (RuntimeException e) {
            log.warn("[CAMERA-LINK-LOST] 수신 설정 조회 실패 - 전원에게 안내: error={}", e.getClass().getSimpleName());
            return guardianIds;
        }
    }

    private boolean acquireCooldown(String sessionId) {
        try {
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(KEY_PREFIX + sessionId, "1",
                    Duration.ofHours(Math.max(1, properties.getLinkLostNotify().getCooldownHours())));
            return Boolean.TRUE.equals(acquired);
        } catch (RuntimeException e) {
            log.warn("[CAMERA-LINK-LOST] 쿨다운 확인 실패 - 보내지 않음(fail-closed): sessionId={}, error={}",
                    sessionId, e.getClass().getSimpleName());
            return false;
        }
    }

    private void releaseCooldown(String sessionId) {
        try {
            redisTemplate.delete(KEY_PREFIX + sessionId);
        } catch (RuntimeException e) {
            log.warn("[CAMERA-LINK-LOST] 쿨다운 해제 실패: sessionId={}, error={}", sessionId, e.getClass().getSimpleName());
        }
    }

    private NotificationContent content(String wardId, String label) {
        String wardName = userRepository.findById(wardId)
                .map(user -> StringUtils.hasText(user.getName()) ? user.getName() : FALLBACK_WARD_NAME)
                .orElse(FALLBACK_WARD_NAME);
        String location = StringUtils.hasText(label) ? label : FALLBACK_LOCATION;
        // 원인을 단정하지 않는다 - 서버는 "목록에 돌아오지 않았다"까지만 안다.
        String body = "%s 댁 %s 카메라의 영상이 확인되지 않아 감시가 멈춰 있을 수 있습니다.\n카메라 기기의 송출 상태를 확인해 주세요."
                .formatted(ElderName.honorific(wardName), location);
        return NotificationContent.of("카메라 연결 확인 필요", body, Map.of(
                "type", "CAMERA_LINK_LOST",
                "wardId", wardId,
                "wardName", wardName,
                "location", location));
    }
}
