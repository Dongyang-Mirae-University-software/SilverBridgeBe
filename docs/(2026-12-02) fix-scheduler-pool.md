# 예약 작업 전용 스케줄러 - `spring.task.scheduling.pool.size: 3` 실제 적용 (2026-12-02)

근거: `.claude/rules/domain-security-policy.md` "운영 설정" B-1의 열린 항목(2026-11-22 발견).

## 문제

`@EnableWebSocketMessageBroker`가 만드는 `messageBrokerTaskScheduler`가 유일한 `TaskScheduler` 빈이었다. Boot 자동 설정은 `TaskScheduler` 빈이 없을 때만 스케줄러를 만들기 때문에, `spring.task.scheduling.pool.size: 3` 설정이 적용되지 않았다. 그래서 `@Scheduled` 15종(2026-12-02 점검 L-2 정정 - 처음에 23곳이라 적은 것은 주석까지 센 숫자)과 AI 화재 수신 재접속 예약이 모두 브로커 풀에서 돌았다(CPU 수만큼 스레드 - gosky 12·vkcs 8, 0단계에서 종료). 그래서 이번 변경은 실효 스레드를 **12·8에서 3으로 줄였다** - 영향은 `audit-impact-scheduler-pool.md` M-1.

## 변경

| 파일 | 내용 |
|---|---|
| `global/config/SchedulingConfig` (신규) | `@Bean("taskScheduler")`, Boot `ThreadPoolTaskSchedulerBuilder`로 만들어 설정(3스레드, `scheduling-`)을 따름. `@Scheduled`는 스케줄러가 여럿이면 이 이름을 고름 |
| `global/config/ScheduledTasksScheduler` (신규) | 종료 단계에서 실행 중인 예약 작업을 **5초까지만** 기다림(`STOP_WAIT_SECONDS`, 사용자 결정) |
| `ShutdownPhases.SCHEDULED_TASKS` | MAX/2+768. 순서는 AI 수신 중단(+1024) → 예약 작업 대기(+768) → 알림 풀 비우기(+512) |
| `AiLiveStreamSubscriber`·`CameraLinkLostNotifier` | `@Qualifier(SchedulingConfig.TASK_SCHEDULER)`. AI 재접속도 3스레드 풀에서 돌게 함(사용자 결정). 수신기는 `@RequiredArgsConstructor` 대신 명시 생성자를 씀(Lombok이 `@Qualifier`를 옮기지 않음) |
| `application.yaml` 주석, 정책 문서 B-1·B-3 | 해소 기록, 종료 예산 91 → 96초 |

## 바뀌지 않는 것

작업 시각과 주기, STOMP 하트비트(브로커 스케줄러), 알림 풀과 AsyncConfig 풀, 웹 종료와 0단계 대기, `stop_grace_period` 100초.

## 종료 동작

- 종료 직전에 돌던 예약 작업이 5초 안에 끝나면, 그 작업이 낸 알림을 알림 풀 비우기 단계가 기다려 준다. 전에는 비운 뒤에 나와 잔여 3초에만 기댔다.
- 5초를 넘는 작업(말벗 마감의 AI 호출 등)의 알림은 전과 같이 잔여 대기에 기댄다.
- 점검 S-2는 남는다. cron이 걸어 둔 1회분은 스케줄러 기본값대로 종료 구간에도 시각이 되면 돈다. 이것을 끄면 카메라 연결 끊김 유예 타이머와 AI 재접속 예약도 함께 버려진다.
  - 후속(2026-12-02): #534가 두 타이머를 `AiStreamTaskScheduler`로 옮긴 뒤 BE #536이 예약 작업 풀에만 끄도록 해소했다 - `(2026-12-02) fix-scheduler-delayed-task-shutdown.md`.

## 검증

- `SchedulingConfigTest`: 브로커 스케줄러가 함께 있어도 `@Scheduled`가 `scheduling-` 스레드에서 돎, 풀 크기 3, 단계, 대기 없음·작업 종료 후 진행·상한 후 진행·콜백 1회
- `ShutdownOrderTest`: 수신 중단 > 예약 작업 > 비우기
- `ShutdownGraceBudgetTest`: `STOP_WAIT_SECONDS` 5초 포함 96초 < 100초
- `SchedulerWiringFullIntegrationTest`(앱 전체): 스케줄러 두 개, 풀 3, 수신기와 연결 끊김 알림이 `taskScheduler`를 받음
- `./gradlew build` 통과. 통합 테스트와 배포 결과는 PR에 적는다.
