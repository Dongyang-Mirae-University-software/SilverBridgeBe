package kr.silverbridge.main.global.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * 예약 작업 전용 스케줄러(2026-12-02, 11-28 전체 점검 M-10).
 *
 * <p><b>왜 직접 두나</b>: {@code @EnableWebSocketMessageBroker}가 만드는 {@code messageBrokerTaskScheduler}가 유일한
 * {@code TaskScheduler} 빈이면 Boot 기본 스케줄러 자동 설정이 물러나({@code @ConditionalOnMissingBean})
 * {@code spring.task.scheduling.*}가 적용되지 않는다. 그 사이 {@code @Scheduled} 전체와 AI WS 재접속이 브로커 풀
 * (크기 = CPU 수, 스레드명 {@code MessageBroker-}, 0단계에서 멈춤)에서 돌았다. 이 빈을 {@link SchedulingConfigurer}로
 * {@code @Scheduled}에 명시적으로 붙이므로, 앞으로 {@code TaskScheduler} 빈이 늘어도 예약 작업이 옮겨 가지 않는다.
 * 브로커 스케줄러는 손대지 않는다(하트비트 설정이 없어 브로커는 쓰지 않는다).</p>
 *
 * <p><b>종료</b>({@link ShutdownPhases#SCHEDULER} = 웹 우아한 종료와 같은 단계):</p>
 * <ul>
 *   <li>컨텍스트 닫힘 이벤트(종료 첫 신호, 단계별 정지보다 먼저)에서 새 실행이 멈춘다. 이때 대기 중이던 지연 작업(다음 cron 1회분·AI 재접속
 *       예약·카메라 끊김 안내 유예)은 <b>취소</b>한다({@code executeExistingDelayedTasksAfterShutdownPolicy=false}, 점검 S-2) -
 *       두면 종료 도중 시각이 되어 Redis·알림 풀이 멈춘 뒤에 시작할 수 있다.</li>
 *   <li>이미 돌고 있던 작업은 이 단계에서 끝나기를 기다린다(단계 상한 {@code timeout-per-shutdown-phase}). 웹 대기와 같은
 *       단계라 대기 시간이 겹쳐 종료 예산이 늘지 않고, 작업이 낸 알림은 뒤의 알림 풀 비우기가 받는다(Redis도 살아 있다).</li>
 *   <li>수신기({@code AiLiveStreamSubscriber})는 이 빈을 {@code ObjectProvider}로만 받는다 - 직접 주입하면 Spring이
 *       이 단계에서 수신기를 먼저 멈춰 수신 중단이 웹 종료 앞으로 당겨진다({@code ShutdownOrderTest}).</li>
 * </ul>
 *
 * <p>크기는 3(2026-12-02 사용자 결정, 정책 B-1). 예약 작업을 더하면 정책 "스케줄러 풀 3스레드" 절의 목록과 함께 다시 본다.</p>
 */
@Configuration
public class SchedulingConfig implements SchedulingConfigurer {

    /** 예약 작업 스케줄러 빈 이름 - 직접 쓰는 곳은 이 이름으로 한정해 받는다(브로커 스케줄러와 구분). */
    public static final String TASK_SCHEDULER = "taskScheduler";

    private final int poolSize;
    private final String threadNamePrefix;

    public SchedulingConfig(@Value("${spring.task.scheduling.pool.size:3}") int poolSize,
                            @Value("${spring.task.scheduling.thread-name-prefix:scheduling-}") String threadNamePrefix) {
        this.poolSize = poolSize;
        this.threadNamePrefix = threadNamePrefix;
    }

    @Bean(name = TASK_SCHEDULER)
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(poolSize);
        scheduler.setThreadNamePrefix(threadNamePrefix);
        scheduler.setPhase(ShutdownPhases.SCHEDULER);
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.setTaskScheduler(taskScheduler());
    }
}
