package kr.silverbridge.main.global;

import kr.silverbridge.main.domain.anomaly.service.CameraLinkLostNotifier;
import kr.silverbridge.main.global.config.ScheduledTasksScheduler;
import kr.silverbridge.main.global.config.SchedulingConfig;
import kr.silverbridge.main.global.config.ShutdownPhases;
import kr.silverbridge.main.support.FullContextIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 앱 전체 컨텍스트의 스케줄러 배선(2026-12-02, 운영 설정 B-1). WebSocket 브로커 스케줄러와 예약 작업 스케줄러가 함께 뜨고,
 * AI 수신 재접속·카메라 연결 끊김 알림이 AI 수신 전용 스케줄러(1스레드)를 쓰며, STOMP 채널 실행기는 그대로인지 본다.
 * ({@code @Scheduled} 처리기는 기반 클래스가 지우므로 실행 스레드는 단위 테스트 {@code SchedulingConfigTest}가 본다.)
 */
class SchedulerWiringFullIntegrationTest extends FullContextIntegrationTest {

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("예약 작업 스케줄러는 3스레드·전용 종료 단계이고, 브로커 스케줄러와 따로 있다")
    void 스케줄러_두_개() {
        ScheduledTasksScheduler scheduler = context.getBean(SchedulingConfig.TASK_SCHEDULER, ScheduledTasksScheduler.class);

        assertThat(scheduler.poolSize()).as("spring.task.scheduling.pool.size").isEqualTo(3);
        assertThat(scheduler.threadNamePrefix()).isEqualTo("scheduling-");
        assertThat(scheduler.getPhase()).isEqualTo(ShutdownPhases.SCHEDULED_TASKS);
        assertThat(context.getBeanNamesForType(TaskScheduler.class))
                .contains(SchedulingConfig.TASK_SCHEDULER, "aiStreamTaskScheduler", "messageBrokerTaskScheduler");
    }

    @Test
    @DisplayName("STOMP 수신·송신 채널 실행기는 메시징 기본 풀이다 - 예약 작업 스케줄러가 끌려가지 않는다")
    void 채널_실행기() {
        for (String name : new String[]{"clientInboundChannelExecutor", "clientOutboundChannelExecutor"}) {
            Object executor = context.getBean(name);
            assertThat(executor).as(name).isInstanceOf(ThreadPoolTaskExecutor.class);
            assertThat(((ThreadPoolTaskExecutor) executor).getThreadNamePrefix()).as(name).doesNotStartWith("scheduling-");
        }
    }

    @Test
    @DisplayName("AI 수신 재접속과 카메라 연결 끊김 알림은 AI 수신 전용 스케줄러를 쓴다(예약 작업 풀과 경쟁하지 않는다, #532 점검 M-1)")
    void 주입처() {
        Object scheduler = context.getBean("aiStreamTaskScheduler");
        assertThat(scheduler).isNotSameAs(context.getBean(SchedulingConfig.TASK_SCHEDULER));

        // 수신기는 TextWebSocketHandler 를 상속해 이 클래스패스에서 타입으로 참조할 수 없다 - 빈 이름으로 꺼낸다
        assertThat(ReflectionTestUtils.getField(context.getBean("aiLiveStreamSubscriber"), "taskScheduler"))
                .isSameAs(scheduler);
        assertThat(ReflectionTestUtils.getField(context.getBean(CameraLinkLostNotifier.class), "taskScheduler"))
                .isSameAs(scheduler);
    }
}
