package kr.silverbridge.main.global.config;

import org.springframework.scheduling.concurrent.ExecutorConfigurationSupport;

/**
 * 우아한 종료 때 우리 빈이 멈추는 단계({@code SmartLifecycle} phase). <b>값이 큰 쪽이 먼저 멈춘다.</b>
 *
 * <p>종료 순서(2026-11-22, 실측 기준 - {@code docs/(2026-11-22) fix-shutdown-order.md}):</p>
 * <pre>
 * MAX            영상 중계 자리(CameraStreamSlots)
 * MAX - 1024     웹 서버 우아한 종료(진행 중 요청 대기)
 * MAX - 2048     웹 서버 정지
 * MAX/2 + 1024   AI 화재 수신 중단            ← {@link #AI_STREAM_SUBSCRIBER} (처리 중이던 프레임을 3초까지 기다린다)
 * MAX/2 + 768    예약 작업 스케줄러           ← {@link #SCHEDULED_TASKS} (실행 중인 @Scheduled 작업을 5초까지 기다린다, 2026-12-02)
 * MAX/2 + 512    긴급·일반 알림 풀 비우기      ← {@link #NOTIFICATION_DRAIN}
 * MAX/2          AsyncConfig 풀 5개(아무것도 하지 않음 - 실제 종료는 빈 파괴 때)
 * 0              WebSocket 브로커(STOMP 하트비트 스케줄러)·Redis(Lettuce)
 * (빈 파괴)       풀 5개 잔여 대기 → 수동 풀(Solapi·Email·AccessLog) → JPA → DB
 * </pre>
 *
 * <p>알림 풀을 비우는 단계가 0보다 커야 하는 이유: Redis가 0단계에서 멈춘다. 그 뒤에 도는 알림 작업은 쿨다운·문자 상한을
 * 확인하지 못해 fail-open(중복 발송)으로 간다. 수신 중단이 비우기보다 먼저여야 하는 이유: 풀을 닫은 뒤 들어온 화재
 * 신호는 이력·쿨다운만 남기고 알림이 폐기된다.</p>
 *
 * <p>수신 중단은 이미 처리에 들어간 프레임이 끝난 뒤에 돌아온다(상한 3초, 2026-11-22 점검 S-1). 그 프레임의 긴급 알림이
 * 비우기 전에 풀에 들어가 있어야 비우기가 기다릴 수 있다. 수신기에는 자기보다 먼저 멈추는 단계의 빈을 주입하지 말 것 -
 * Spring은 어떤 빈을 멈추기 전에 그 빈에 의존하는 빈부터 멈추므로 수신 중단이 그 단계로 당겨진다({@code ShutdownOrderTest}).</p>
 *
 * <p>값을 바꾸면 {@code ShutdownOrderTest}가 순서를 다시 확인한다. 예약 작업 스케줄러는 비우기보다 먼저 멈춰야 한다 -
 * 진행 중이던 예약 작업(말벗 마감 등)이 비운 뒤에 알림을 내면 잔여 대기에만 기댄다. 수신기는 이 스케줄러(재접속 예약)에 의존하지만
 * 스케줄러가 수신기보다 늦게 멈추므로 수신 중단이 당겨지지 않는다(2026-12-02).</p>
 */
public final class ShutdownPhases {

    /** AI 화재 수신 중단 - 웹 서버가 멈춘 뒤, 알림 풀을 비우기 직전. */
    public static final int AI_STREAM_SUBSCRIBER = ExecutorConfigurationSupport.DEFAULT_PHASE + 1024;

    /** 예약 작업 스케줄러({@link ScheduledTasksScheduler}) - 수신 중단 뒤, 알림 풀 비우기 전. */
    public static final int SCHEDULED_TASKS = ExecutorConfigurationSupport.DEFAULT_PHASE + 768;
    /** 긴급·일반 알림 풀 비우기 - 수신 중단 뒤, Redis(0단계)가 멈추기 전. */
    public static final int NOTIFICATION_DRAIN = ExecutorConfigurationSupport.DEFAULT_PHASE + 512;

    private ShutdownPhases() {
    }
}
