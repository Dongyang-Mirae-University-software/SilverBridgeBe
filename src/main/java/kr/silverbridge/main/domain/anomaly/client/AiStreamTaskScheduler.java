package kr.silverbridge.main.domain.anomaly.client;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledFuture;

/**
 * AI 화재 수신 전용 스케줄러(1스레드, {@code ai-stream-}) - 재접속·재동기화·카메라 연결 끊김 유예 타이머만 돈다
 * (2026-12-02, #532 영향 범위 점검 M-1).
 *
 * <p>예약 작업 풀({@code taskScheduler}, 3스레드)에 두면 AI가 느릴 때 말벗 마감(최대 15분)·탈퇴 삭제 재시도(최대 8분)가 2스레드를
 * 잡고, 남은 1스레드를 복약 등과 나눠 써 화재 수신 재접속이 밀린다. 여기서 도는 작업은 짧다 - 끊김 알림 발송은 알림 풀로 넘긴다.</p>
 *
 * <p>{@code TaskScheduler}만 구현한다. 안쪽 {@code ThreadPoolTaskScheduler}를 빈으로 내놓지 말 것 - 그 클래스는
 * {@code AsyncTaskExecutor}라 Boot WebSocket 자동 설정이 STOMP 채널 실행기로 끌어간다({@code ScheduledTasksScheduler} 참고).
 * 종료 단계에 끼지 않는다: 수신기 {@code stop()}이 재동기화를 취소하고 연결을 닫으면(끊김 유예 타이머도 그때 모두 취소) 남는 작업이
 * 없다. 빈 파괴 때 기다리지 않고 닫는다(0초 종료 훅).</p>
 */
@Component(AiStreamTaskScheduler.BEAN_NAME)
public class AiStreamTaskScheduler implements TaskScheduler, DisposableBean {

    public static final String BEAN_NAME = "aiStreamTaskScheduler";

    private final ThreadPoolTaskScheduler delegate = new ThreadPoolTaskScheduler();

    public AiStreamTaskScheduler() {
        delegate.setPoolSize(1);
        delegate.setThreadNamePrefix("ai-stream-");
        delegate.setDaemon(true);
        delegate.setRemoveOnCancelPolicy(true);
        delegate.initialize();
    }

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

    @Override
    public void destroy() {
        delegate.shutdown();
    }
}
