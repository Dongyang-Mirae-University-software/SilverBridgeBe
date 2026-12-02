package kr.silverbridge.main.domain.anomaly.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.AsyncTaskExecutor;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** AI 수신 전용 스케줄러(2026-12-02, #532 점검 M-1). */
class AiStreamTaskSchedulerTest {

    @Test
    @DisplayName("예약 작업 풀이 아닌 ai-stream- 전용 스레드에서 돈다")
    void runsOnDedicatedThread() throws Exception {
        AiStreamTaskScheduler scheduler = new AiStreamTaskScheduler();
        try {
            CountDownLatch ran = new CountDownLatch(1);
            AtomicReference<String> thread = new AtomicReference<>();
            scheduler.schedule(() -> {
                thread.set(Thread.currentThread().getName());
                ran.countDown();
            }, Instant.now());

            assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(thread.get()).startsWith("ai-stream-");
        } finally {
            scheduler.destroy();
        }
    }

    @Test
    @DisplayName("실행기 후보가 아니다 - Boot 가 STOMP 채널 실행기로 끌어가지 않는다")
    void notAnExecutorCandidate() {
        assertThat(AsyncTaskExecutor.class.isAssignableFrom(AiStreamTaskScheduler.class)).isFalse();
        assertThat(Executor.class.isAssignableFrom(AiStreamTaskScheduler.class)).isFalse();
    }

    @Test
    @DisplayName("빈 파괴 뒤에는 새 예약을 받지 않는다(기다리지 않고 닫는다)")
    void destroyStopsScheduling() {
        AiStreamTaskScheduler scheduler = new AiStreamTaskScheduler();
        scheduler.destroy();

        assertThatThrownBy(() -> scheduler.schedule(() -> { }, Instant.now()))
                .isInstanceOf(RejectedExecutionException.class);
    }
}
