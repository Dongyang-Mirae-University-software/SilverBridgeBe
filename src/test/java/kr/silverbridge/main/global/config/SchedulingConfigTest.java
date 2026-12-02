package kr.silverbridge.main.global.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 예약 작업 전용 스케줄러(2026-12-02, 11-28 전체 점검 M-10).
 *
 * <p>예전에는 WebSocket 브로커 스케줄러가 유일한 {@code TaskScheduler} 빈이라 Boot 기본 스케줄러가 만들어지지 않았고,
 * {@code @Scheduled} 전체가 브로커 풀({@code MessageBroker-})에서 돌았다. 여기서는 브로커 스케줄러 자리를 함께 두고도
 * 예약 작업이 전용 풀({@code scheduling-})로 가는지, 종료 때 지연 작업 취소(S-2)와 진행 중 작업 대기 순서를 본다.
 * 종료 단계 값·예산은 {@link ShutdownOrderTest}·{@link ShutdownGraceBudgetTest}가 본다.</p>
 */
class SchedulingConfigTest {

    private static final Path MAIN_SOURCES = Path.of("src/main/java");
    private static final Pattern SCHEDULED = Pattern.compile("(?m)^\\s*@Scheduled\\((.*)\\)\\s*$");

    /** 정책 "스케줄러 풀 3스레드" 절의 목록 수. 바뀌면 풀 크기를 다시 보고 정책 목록·이 값을 함께 고칠 것. */
    private static final int SCHEDULED_TASKS = 15;

    @Test
    @DisplayName("전용 스케줄러: 3스레드·scheduling- 스레드명·웹 우아한 종료 단계·종료 신호 때 지연 작업 취소")
    void 스케줄러_설정() {
        ThreadPoolTaskScheduler scheduler = new SchedulingConfig(3, "scheduling-").taskScheduler();

        assertThat(scheduler.getPoolSize()).isEqualTo(3);
        assertThat(scheduler.getThreadNamePrefix()).isEqualTo("scheduling-");
        assertThat(scheduler.getPhase()).isEqualTo(ShutdownPhases.SCHEDULER);
        assertThat(ReflectionTestUtils.getField(scheduler, "executeExistingDelayedTasksAfterShutdownPolicy"))
                .as("S-2: 종료 신호 때 대기 중인 지연 작업(다음 cron 1회분 등)을 취소한다").isEqualTo(false);
        assertThat(ReflectionTestUtils.getField(scheduler, "waitForTasksToCompleteOnShutdown"))
                .as("true면 종료 신호 때 멈추지 않고 빈 파괴까지 계속 실행한다(늦은 종료)").isEqualTo(false);
    }

    @Test
    @DisplayName("@Scheduled는 브로커 스케줄러가 함께 있어도 전용 스케줄러(scheduling-) 스레드에서 돈다")
    void 예약_작업은_전용_스케줄러에서_돈다() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(SchedulingConfig.class, SchedulingOn.class);
            context.registerBean("messageBrokerTaskScheduler", ThreadPoolTaskScheduler.class, () -> {
                ThreadPoolTaskScheduler broker = new ThreadPoolTaskScheduler();
                broker.setThreadNamePrefix("MessageBroker-");
                return broker;
            });
            context.registerBean(Probe.class, Probe::new);
            context.refresh();

            Probe probe = context.getBean(Probe.class);
            assertThat(probe.ran.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(probe.threadName.get()).startsWith("scheduling-");
        }
    }

    @Test
    @DisplayName("S-2: 종료 신호 때 대기 중이던 지연 작업은 종료 도중 시각이 와도 실행되지 않는다")
    void 종료_신호_때_대기_중인_지연_작업은_취소된다() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(SchedulingConfig.class);
        ThreadPoolTaskScheduler scheduler = context.getBean(SchedulingConfig.TASK_SCHEDULER, ThreadPoolTaskScheduler.class);
        scheduler.schedule(() -> ran.set(true), Instant.now().plusMillis(300));

        context.close();
        Thread.sleep(600);

        assertThat(ran).as("종료 뒤 시각이 된 지연 작업").isFalse();
    }

    @Test
    @DisplayName("진행 중이던 예약 작업은 알림 풀 비우기 단계 전에 끝난다 - 작업이 낸 알림을 비우기가 받고, Redis(0단계)도 살아 있다")
    void 진행_중_예약_작업은_비우기_단계_전에_끝난다() throws Exception {
        AtomicBoolean jobDone = new AtomicBoolean();
        AtomicReference<Boolean> doneAtDrain = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);

        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.register(SchedulingConfig.class);
        context.registerBean("drainPhase", PhaseRecorder.class,
                () -> new PhaseRecorder(ShutdownPhases.NOTIFICATION_DRAIN, () -> doneAtDrain.set(jobDone.get())));
        context.refresh();
        context.getBean(SchedulingConfig.TASK_SCHEDULER, ThreadPoolTaskScheduler.class).schedule(() -> {
            started.countDown();
            sleep(500);
            jobDone.set(true);
        }, Instant.now());
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        context.close();

        assertThat(doneAtDrain.get()).as("비우기 단계에 이르렀을 때 예약 작업은 이미 끝나 있다").isTrue();
    }

    @Test
    @DisplayName("@Scheduled는 15종이고 어느 것도 다른 스케줄러를 지정하지 않는다 - 늘면 풀 크기·정책 목록을 다시 볼 것")
    void 예약_작업_목록() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN_SOURCES)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                Matcher matcher = SCHEDULED.matcher(Files.readString(file));
                while (matcher.find()) {
                    found.add(file.getFileName() + " " + matcher.group(1));
                }
            }
        }

        assertThat(found).as("@Scheduled 목록").hasSize(SCHEDULED_TASKS);
        assertThat(found).as("scheduler 속성으로 다른 스케줄러를 고르면 전용 풀을 벗어난다")
                .noneMatch(entry -> entry.contains("scheduler"));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Configuration
    @EnableScheduling
    static class SchedulingOn {
    }

    static class Probe {

        final CountDownLatch ran = new CountDownLatch(1);
        final AtomicReference<String> threadName = new AtomicReference<>();

        @Scheduled(fixedDelay = 60_000)
        void tick() {
            threadName.compareAndSet(null, Thread.currentThread().getName());
            ran.countDown();
        }
    }

    /** 정해진 단계에서 멈출 때 {@code onStop}을 실행하는 대역. */
    private static final class PhaseRecorder implements SmartLifecycle {

        private final int phase;
        private final Runnable onStop;
        private volatile boolean running;

        private PhaseRecorder(int phase, Runnable onStop) {
            this.phase = phase;
            this.onStop = onStop;
        }

        @Override
        public void start() {
            running = true;
        }

        @Override
        public void stop() {
            running = false;
            onStop.run();
        }

        @Override
        public boolean isRunning() {
            return running;
        }

        @Override
        public int getPhase() {
            return phase;
        }
    }
}
