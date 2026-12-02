package kr.silverbridge.main.global.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@code @Scheduled} 작업이 도는 전용 스케줄러(2026-12-02, 운영 설정 B-1 열린 항목 해소). AI 화재 수신 재접속·재동기화·카메라 끊김
 * 유예는 여기가 아니라 {@code AiStreamTaskScheduler}(1스레드)에서 돈다 - AI가 느릴 때 AI를 부르는 예약 작업이 이 풀을 잡아도
 * 재접속이 밀리지 않게(#532 영향 범위 점검 M-1).
 *
 * <p>전에는 {@code @EnableWebSocketMessageBroker}가 만드는 {@code messageBrokerTaskScheduler}가 유일한 {@code TaskScheduler}
 * 빈이라 Boot 기본 스케줄러가 만들어지지 않았고, {@code spring.task.scheduling.pool.size: 3}이 적용되지 않은 채 모든 예약 작업이
 * 그 풀(0단계)에서 돌았다. 안쪽 풀은 Boot 빌더로 만들어 그 설정(3스레드, {@code scheduling-})을 따른다.</p>
 *
 * <p><b>{@code ThreadPoolTaskScheduler}를 빈으로 직접 내놓지 않고 감싸는 이유</b>: 그 클래스는 {@code AsyncTaskExecutor}이기도 하다.
 * Boot WebSocket 자동 설정은 {@code AsyncTaskExecutor} 빈이 하나뿐이면 그것을 STOMP 수신·송신 채널 실행기로 쓰고, 메시징 설정이
 * 그 단계를 0으로 덮는다. {@code AsyncConfig} 풀은 반환 타입이 {@code Executor}라 후보에 안 잡혀, 스케줄러를 그대로 내놓으면
 * WebSocket 메시지 처리까지 이 3스레드로 몰린다(2026-12-02 통합 테스트에서 발견). 이 클래스는 {@code TaskScheduler}만 구현한다 -
 * {@code AsyncTaskExecutor}·{@code Executor}를 구현하게 바꾸지 말 것({@code SchedulingConfigTest}가 막는다).</p>
 *
 * <p><b>종료</b>: 컨텍스트가 닫히면 안쪽 실행기를 닫아 주기형(fixedDelay·fixedRate) 예약을 취소하고({@code ExecutorConfigurationSupport}
 * 기본 동작), cron처럼 이미 걸어 둔 1회분 지연 작업도 함께 버린다(2026-12-02 점검 S-2 - 기본값이면 종료 구간에 시각이 된 cron 1회분이
 * 예약 작업 단계를 지난 뒤에도 시작해 알림 비우기·Redis 정지와 엇갈린다). 이 정책은 이 풀에만 건다 - AI 재접속 예약·카메라 끊김 유예
 * 타이머는 {@code AiStreamTaskScheduler}에 있어 영향이 없다. 자기 단계
 * ({@link ShutdownPhases#SCHEDULED_TASKS} - 수신 중단 뒤·알림 풀 비우기 전)에서 실행 중이던 예약 작업을 기다린다. 그래야 그 작업이 낸
 * 알림을 비우기 단계가 기다려 준다. 대기는 {@link #STOP_WAIT_SECONDS}초에서 끊는다 - 단계 대기(15초)를 통째로 쓰면 종료 예산
 * (100초)을 넘는다({@code ShutdownGraceBudgetTest}). 그보다 긴 작업(말벗 마감의 AI 호출 등)의 알림은 풀 잔여 대기에 기댄다.</p>
 */
@Slf4j
public class ScheduledTasksScheduler implements TaskScheduler, SmartLifecycle, ApplicationContextAware,
        ApplicationListener<ContextClosedEvent>, InitializingBean, DisposableBean {

    /** 종료 단계에서 실행 중인 예약 작업을 기다리는 상한(초). 종료 예산에 들어간다. */
    static final long STOP_WAIT_SECONDS = 5;

    private final ThreadPoolTaskScheduler delegate;
    private final Duration stopWait;

    public ScheduledTasksScheduler(ThreadPoolTaskScheduler delegate) {
        this(delegate, Duration.ofSeconds(STOP_WAIT_SECONDS));
    }

    ScheduledTasksScheduler(ThreadPoolTaskScheduler delegate, Duration stopWait) {
        this.delegate = delegate;
        this.stopWait = stopWait;
        // S-2: 종료 신호 뒤에는 대기 중인 1회분 지연 작업(cron 다음 회차)을 실행하지 않는다. 초기화 전에 걸어야 안쪽 실행기에 들어간다.
        delegate.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    // ─── TaskScheduler ─────────────────────────────────────────────

    @Override
    public Clock getClock() {
        return delegate.getClock();
    }

    @Override
    public ScheduledFuture<?> schedule(Runnable task, Trigger trigger) {
        return delegate.schedule(task, trigger);
    }

    @Override
    public ScheduledFuture<?> schedule(Runnable task, Instant startTime) {
        return delegate.schedule(task, startTime);
    }

    @Override
    public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, Instant startTime, Duration period) {
        return delegate.scheduleAtFixedRate(task, startTime, period);
    }

    @Override
    public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, Duration period) {
        return delegate.scheduleAtFixedRate(task, period);
    }

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Instant startTime, Duration delay) {
        return delegate.scheduleWithFixedDelay(task, startTime, delay);
    }

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Duration delay) {
        return delegate.scheduleWithFixedDelay(task, delay);
    }

    // ─── 생명주기(안쪽 풀에 그대로 넘긴다, 단계와 대기 상한만 우리 것) ─────────────────

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) {
        delegate.setApplicationContext(applicationContext);
    }

    @Override
    public void afterPropertiesSet() {
        delegate.afterPropertiesSet();
    }

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        delegate.onApplicationEvent(event);
    }

    @Override
    public void destroy() {
        delegate.destroy();
    }

    @Override
    public void start() {
        delegate.start();
    }

    @Override
    public void stop() {
        delegate.stop();
    }

    @Override
    public boolean isRunning() {
        return delegate.isRunning();
    }

    @Override
    public int getPhase() {
        return ShutdownPhases.SCHEDULED_TASKS;
    }

    @Override
    public void stop(Runnable callback) {
        AtomicBoolean done = new AtomicBoolean();
        Runnable once = () -> {
            if (done.compareAndSet(false, true)) {
                callback.run();
            }
        };
        delegate.stop(once);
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

    /** 안쪽 풀 크기(설정 확인용). */
    public int poolSize() {
        return delegate.getScheduledThreadPoolExecutor().getCorePoolSize();
    }

    /** 안쪽 풀 스레드 이름 앞부분(설정 확인용). */
    public String threadNamePrefix() {
        return delegate.getThreadNamePrefix();
    }
}
