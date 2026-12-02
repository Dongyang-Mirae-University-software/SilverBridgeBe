package kr.silverbridge.main.global.config;

import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 예약 작업 전용 스케줄러 빈(2026-12-02). 이름이 {@value #TASK_SCHEDULER}라서, {@code TaskScheduler} 빈이 여럿일 때
 * {@code @Scheduled}가 이 빈을 고른다(STOMP 하트비트는 {@code messageBrokerTaskScheduler}에 그대로 남는다).
 * {@code TaskScheduler}를 주입받는 곳은 {@code @Qualifier}로 빈 이름을 명시한다 - 빈이 셋(이것·{@code aiStreamTaskScheduler}·브로커)이라
 * 타입만으로는 고를 수 없다({@code TaskSchedulerWiringGuardTest}).
 * 안쪽 {@code ThreadPoolTaskScheduler}는 빈으로 내놓지 않는다 - 이유는 {@link ScheduledTasksScheduler}.
 */
@Configuration(proxyBeanMethods = false)
public class SchedulingConfig {

    public static final String TASK_SCHEDULER = "taskScheduler";

    @Bean(name = TASK_SCHEDULER)
    public ScheduledTasksScheduler taskScheduler(ThreadPoolTaskSchedulerBuilder builder) {
        return new ScheduledTasksScheduler(builder.build());
    }
}
