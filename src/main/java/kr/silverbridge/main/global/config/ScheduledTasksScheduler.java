package kr.silverbridge.main.global.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@code @Scheduled} 작업과 AI 화재 수신 재접속 예약이 도는 전용 스케줄러(2026-12-02, 운영 설정 B-1 열린 항목 해소).
 *
 * <p>전에는 {@code @EnableWebSocketMessageBroker}가 만드는 {@code messageBrokerTaskScheduler}가 유일한 {@code TaskScheduler}
 * 빈이라 Boot 기본 스케줄러가 만들어지지 않았고, {@code spring.task.scheduling.pool.size: 3}이 적용되지 않은 채 모든 예약 작업이
 * 그 풀(0단계)에서 돌았다. 이 빈은 Boot 빌더로 만들어 그 설정(3스레드, {@code scheduling-})을 따른다.</p>
 *
 * <p><b>종료</b>: 컨텍스트가 닫히면 실행기를 닫아 주기형(fixedDelay·fixedRate) 예약을 취소하고({@code ExecutorConfigurationSupport}
 * 기본 동작 - cron처럼 이미 걸린 1회분 지연 작업은 기본값대로 시각이 되면 돈다, 정책 문서 점검 S-2), 자기 단계
 * ({@link ShutdownPhases#SCHEDULED_TASKS} - 수신 중단 뒤·알림 풀 비우기 전)에서 실행 중이던 예약 작업을 기다린다. 그래야 그 작업이 낸
 * 알림을 비우기 단계가 기다려 준다. 대기는 {@link #STOP_WAIT_SECONDS}초에서 끊는다 - 단계 대기(15초)를 통째로 쓰면 종료 예산
 * (100초)을 넘는다({@code ShutdownGraceBudgetTest}). 그보다 긴 작업(말벗 마감의 AI 호출 등)의 알림은 풀 잔여 대기에 기댄다.</p>
 *
 * <p>{@code implements SmartLifecycle}은 상위 클래스와 겹치지만 종료 훅 목록 검사({@code ShutdownGraceBudgetTest})가 이 클래스를
 * 찾도록 적어 둔다.</p>
 */
@Slf4j
public class ScheduledTasksScheduler extends ThreadPoolTaskScheduler implements SmartLifecycle {

    /** 종료 단계에서 실행 중인 예약 작업을 기다리는 상한(초). 종료 예산에 들어간다. */
    static final long STOP_WAIT_SECONDS = 5;

    private final Duration stopWait;

    public ScheduledTasksScheduler() {
        this(Duration.ofSeconds(STOP_WAIT_SECONDS));
    }

    ScheduledTasksScheduler(Duration stopWait) {
        this.stopWait = stopWait;
    }

    @Override
    public void stop(Runnable callback) {
        AtomicBoolean done = new AtomicBoolean();
        Runnable once = () -> {
            if (done.compareAndSet(false, true)) {
                callback.run();
            }
        };
        super.stop(once);
        if (!done.get()) {
            CompletableFuture.delayedExecutor(stopWait.toMillis(), TimeUnit.MILLISECONDS).execute(() -> {
                if (!done.get()) {
                    log.warn("[SCHEDULER-STOP] running scheduled task not finished within {}ms - continuing shutdown",
                            stopWait.toMillis());
                }
                once.run();
            });
        }
    }
}
