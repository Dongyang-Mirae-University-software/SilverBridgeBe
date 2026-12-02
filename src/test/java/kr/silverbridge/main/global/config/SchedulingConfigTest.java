package kr.silverbridge.main.global.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 예약 작업 전용 스케줄러(2026-12-02, 운영 설정 B-1). WebSocket 브로커 스케줄러가 함께 있어도 {@code @Scheduled}가 이 풀에서 돌고,
 * 종료 단계에서 실행 중인 작업을 상한까지만 기다리며, STOMP 채널 실행기 후보({@code AsyncTaskExecutor})가 되지 않는지 본다.
 */
class SchedulingConfigTest {

    @Test
    @DisplayName("스케줄러 빈이 둘이어도(@EnableWebSocketMessageBroker) @Scheduled 는 taskScheduler(3스레드, scheduling-)에서 돈다")
    void scheduledRunsOnTaskScheduler() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(Wiring.class)) {
            Probe probe = context.getBean(Probe.class);
            assertThat(probe.ran.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(probe.thread.get()).startsWith("scheduling-");

            ScheduledTasksScheduler scheduler = context.getBean(SchedulingConfig.TASK_SCHEDULER, ScheduledTasksScheduler.class);
            assertThat(scheduler.poolSize()).isEqualTo(3);
            assertThat(scheduler.getPhase()).isEqualTo(ShutdownPhases.SCHEDULED_TASKS);
        }
    }

    @Test
    @DisplayName("STOMP 채널 실행기 후보가 되지 않는다 - Boot 는 AsyncTaskExecutor 빈이 하나뿐이면 그것을 WebSocket 수신·송신 실행기로 쓴다")
    void notAnExecutorCandidate() {
        assertThat(AsyncTaskExecutor.class.isAssignableFrom(ScheduledTasksScheduler.class)).isFalse();
        assertThat(Executor.class.isAssignableFrom(ScheduledTasksScheduler.class)).isFalse();
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(Wiring.class)) {
            assertThat(context.getBeansOfType(AsyncTaskExecutor.class)).doesNotContainKey(SchedulingConfig.TASK_SCHEDULER);
        }
    }

    @Test
    @DisplayName("실행 중인 예약 작업이 없으면 종료 단계는 바로 넘어간다")
    void stopWithoutRunningTaskCompletesImmediately() {
        ScheduledTasksScheduler scheduler = scheduler(Duration.ofSeconds(5));
        try {
            AtomicInteger calls = new AtomicInteger();
            scheduler.stop(calls::incrementAndGet);
            assertThat(calls.get()).isEqualTo(1);
        } finally {
            scheduler.destroy();
        }
    }

    @Test
    @DisplayName("실행 중인 작업이 끝나면 그때 넘어가고, 상한이 지나도 한 번만 알린다")
    void stopWaitsForRunningTaskThenCompletesOnce() throws Exception {
        ScheduledTasksScheduler scheduler = scheduler(Duration.ofMillis(800));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            scheduler.schedule(() -> {
                started.countDown();
                await(release);
            }, Instant.now());
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

            AtomicInteger calls = new AtomicInteger();
            CountDownLatch completed = new CountDownLatch(1);
            scheduler.stop(() -> {
                calls.incrementAndGet();
                completed.countDown();
            });
            assertThat(completed.await(200, TimeUnit.MILLISECONDS)).as("작업이 도는 동안은 기다린다").isFalse();

            release.countDown();
            assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(1200);   // 상한 타이머가 지나도
            assertThat(calls.get()).as("콜백은 한 번만").isEqualTo(1);
        } finally {
            release.countDown();
            scheduler.destroy();
        }
    }

    @Test
    @DisplayName("상한을 넘기는 작업은 기다리지 않고 넘어간다(종료 예산)")
    void stopGivesUpAfterLimit() throws Exception {
        ScheduledTasksScheduler scheduler = scheduler(Duration.ofMillis(300));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            scheduler.schedule(() -> {
                started.countDown();
                await(release);
            }, Instant.now());
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

            CountDownLatch completed = new CountDownLatch(1);
            long begin = System.nanoTime();
            scheduler.stop(completed::countDown);
            assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(Duration.ofNanos(System.nanoTime() - begin)).isBetween(Duration.ofMillis(250), Duration.ofSeconds(3));
        } finally {
            release.countDown();
            scheduler.destroy();
        }
    }

    @Test
    @DisplayName("S-2: 종료 신호 뒤에는 이미 걸어 둔 1회분 지연 작업(cron 다음 회차)을 실행하지 않는다")
    void delayedTaskDroppedOnShutdown() throws Exception {
        GenericApplicationContext context = new GenericApplicationContext();
        ScheduledTasksScheduler scheduler = scheduler(Duration.ofSeconds(5), context);
        CountDownLatch ran = new CountDownLatch(1);
        try {
            scheduler.schedule(ran::countDown, Instant.now().plusMillis(300));
            scheduler.onApplicationEvent(new ContextClosedEvent(context));
            assertThat(ran.await(1, TimeUnit.SECONDS)).as("종료 뒤 시각이 된 지연 작업은 돌지 않는다").isFalse();
        } finally {
            scheduler.destroy();
        }
    }

    @Test
    @DisplayName("S-2 대조: 정책을 걸지 않은 풀(기본값)은 종료 뒤에도 지연 작업을 실행한다 - 위 테스트가 의미 있는지 확인")
    void defaultPolicyRunsDelayedTaskAfterShutdown() throws Exception {
        GenericApplicationContext context = new GenericApplicationContext();
        ThreadPoolTaskScheduler pool = new ThreadPoolTaskScheduler();
        pool.setPoolSize(1);
        pool.setApplicationContext(context);
        pool.afterPropertiesSet();
        CountDownLatch ran = new CountDownLatch(1);
        try {
            pool.schedule(ran::countDown, Instant.now().plusMillis(300));
            pool.onApplicationEvent(new ContextClosedEvent(context));
            assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.destroy();
        }
    }

    @Test
    @DisplayName("종료 예산에 들어가는 대기 상한은 5초다")
    void stopWaitConstant() {
        assertThat(ScheduledTasksScheduler.STOP_WAIT_SECONDS).isEqualTo(5);
    }

    private static ScheduledTasksScheduler scheduler(Duration stopWait) {
        return scheduler(stopWait, null);
    }

    private static ScheduledTasksScheduler scheduler(Duration stopWait, GenericApplicationContext context) {
        ThreadPoolTaskScheduler pool = new ThreadPoolTaskScheduler();
        pool.setPoolSize(2);
        ScheduledTasksScheduler scheduler = new ScheduledTasksScheduler(pool, stopWait);
        if (context != null) {
            scheduler.setApplicationContext(context);
        }
        scheduler.afterPropertiesSet();
        return scheduler;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Configuration
    @EnableScheduling
    @Import(SchedulingConfig.class)
    static class Wiring {

        @Bean
        ThreadPoolTaskSchedulerBuilder threadPoolTaskSchedulerBuilder() {
            return new ThreadPoolTaskSchedulerBuilder().poolSize(3).threadNamePrefix("scheduling-");
        }

        /** {@code @EnableWebSocketMessageBroker}가 만드는 스케줄러 자리. */
        @Bean
        ThreadPoolTaskScheduler messageBrokerTaskScheduler() {
            ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
            scheduler.setThreadNamePrefix("MessageBroker-");
            return scheduler;
        }

        @Bean
        Probe probe() {
            return new Probe();
        }
    }

    static class Probe {
        final CountDownLatch ran = new CountDownLatch(1);
        final AtomicReference<String> thread = new AtomicReference<>();

        @Scheduled(fixedDelay = 60_000)
        void tick() {
            thread.compareAndSet(null, Thread.currentThread().getName());
            ran.countDown();
        }
    }
}
