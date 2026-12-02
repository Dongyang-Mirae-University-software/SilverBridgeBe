package kr.silverbridge.main.global.config;

import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 예약 작업 전용 스케줄러 빈(2026-12-02). 이름이 {@value #TASK_SCHEDULER}라서, {@code TaskScheduler} 빈이 여럿일 때
 * {@code @Scheduled}가 이 빈을 고른다(STOMP 하트비트는 {@code messageBrokerTaskScheduler}에 그대로 남는다).
 * {@code TaskScheduler}를 주입받는 곳은 {@code @Qualifier(TASK_SCHEDULER)}로 이 빈을 명시한다 - 빈이 둘이라 타입만으로는 고를 수 없다.
 */
@Configuration(proxyBeanMethods = false)
public class SchedulingConfig {

    public static final String TASK_SCHEDULER = "taskScheduler";

    @Bean(name = TASK_SCHEDULER)
    public ScheduledTasksScheduler taskScheduler(ThreadPoolTaskSchedulerBuilder builder) {
        ScheduledTasksScheduler scheduler = builder.configure(new ScheduledTasksScheduler());
        scheduler.setPhase(ShutdownPhases.SCHEDULED_TASKS);
        return scheduler;
    }
}
