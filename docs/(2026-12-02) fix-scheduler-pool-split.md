# (2026-12-02) 예약 작업 전용 스케줄러 분리 + 종료 순서 정리 (M-10, S-2)

> 근거: `(2026-11-28) audit-full-2026-11-end.md` M-10, `(2026-11-22) audit-shutdown-order.md` S-2, 정책 `domain-security-policy.md` "운영 설정" B-1·B-3.
> 사용자 결정(2026-12-02): 풀 3스레드 / 웹 우아한 종료와 같은 단계 / S-2 함께 조치.

## 1. 문제 (PHASE 0 확인)

| 항목 | 실제 |
|---|---|
| `TaskScheduler` 빈 | `@EnableWebSocketMessageBroker`의 `messageBrokerTaskScheduler` 하나뿐 → Boot 기본 스케줄러 자동 설정이 물러나 `spring.task.scheduling.pool.size: 3`이 쓰이지 않았다 |
| 예약 작업 실행 위치 | `@Scheduled` 15종·AI WS 재접속·재동기화·카메라 끊김 안내 유예가 브로커 풀(CPU 수, `MessageBroker-`)에서 돌았다 |
| 종료 | 브로커 스케줄러는 0단계(Redis와 같은 단계)에서 진행 중 작업을 기다렸다 → 작업이 낸 알림은 비우기 뒤라 잔여 3초에만 기댔다 |
| S-2 | 종료 신호 때 대기 중이던 지연 작업(다음 cron 1회분 등)이 종료 도중 시각이 되면 실행됐다(`ScheduledThreadPoolExecutor` 기본 정책) |
| 브로커 | `enableSimpleBroker("/topic")`만, 하트비트 없음 → 브로커는 스케줄러를 쓰지 않는다. 손대지 않음 |

Spring 7.0.9 소스로 확인한 동작:
- 스케줄러는 컨텍스트 닫힘 이벤트(단계별 정지보다 먼저)에서 `shutdown()`해 새 실행을 멈춘다(`waitForTasksToCompleteOnShutdown=false`일 때).
- 자기 단계에서 `stop(callback)`으로 진행 중 작업이 끝나기를 기다린다(단계 상한 15초).
- `DefaultLifecycleProcessor.doStop`은 어떤 Lifecycle 빈을 멈추기 전에 **그 빈을 주입받은 Lifecycle 빈부터** 멈춘다. `ObjectProvider` 조회는 의존 관계를 등록하지 않는다.

## 2. 변경

| 파일 | 내용 |
|---|---|
| `global/config/SchedulingConfig` (신규) | `taskScheduler` 빈(`ThreadPoolTaskScheduler`, `spring.task.scheduling.pool.size`=3, 스레드명 `scheduling-`, 단계 `ShutdownPhases.SCHEDULER`, `executeExistingDelayedTasksAfterShutdownPolicy=false`, `removeOnCancelPolicy=true`) + `SchedulingConfigurer`로 `@Scheduled`에 명시 연결 - 앞으로 `TaskScheduler` 빈이 늘어도 예약 작업이 옮겨 가지 않는다 |
| `ShutdownPhases` | `SCHEDULER = MAX - 1024`(웹 우아한 종료와 같은 단계) 추가, 순서 표 갱신 |
| `AiLiveStreamSubscriber` | 스케줄러를 `@Qualifier("taskScheduler") ObjectProvider<TaskScheduler>`로 받는다(직접 주입하면 수신 중단이 웹 종료 앞으로 당겨진다). 재접속 예약이 종료 중 거절되면 INFO 한 줄 |
| `CameraLinkLostNotifier` | `@Qualifier("taskScheduler")`, 종료 중 예약 거절은 INFO 한 줄 |
| `application.yaml` | 주석만(풀 값이 이제 적용됨, 예산 설명) |

### 종료 순서 (바뀐 부분 굵게)

```
(종료 첫 신호)   컨텍스트 닫힘 이벤트 - **예약 스케줄러 새 실행 중단 + 대기 중 지연 작업 취소(S-2)**
MAX - 1024     웹 우아한 종료 + **진행 중 예약 작업 대기(같은 단계, 상한 15초 공유)**
MAX - 2048     웹 정지
MAX/2 + 1024   AI 화재 수신 중단(3초)
MAX/2 + 512    알림 풀 비우기(25초) ← 예약 작업이 낸 알림도 여기서 받는다
0              WebSocket 브로커·그 스케줄러·Redis
```

예산은 그대로 **91초 < 100초**(막히는 단계 2개: 웹 우아한 종료(+예약 작업) · 0단계 WebSocket 실행기).

### 바뀌지 않는 것
각 작업의 주기·내용, 알림 executor 정책(포화 폐기, CallerRuns 금지), WebSocket 브로커 동작, `stop_grace_period`.

### 수용한 한계
- 15초를 넘는 예약 작업(말벗 마감 AI 호출 최대 90초 등)은 단계 상한 뒤 계속 돌다가 빈 파괴 때 인터럽트된다(이전과 같음).
- 종료 신호 때 유예 중이던 카메라 끊김 안내는 취소된다 - 재시작 자체가 만든 끊김을 알리지 않는 쪽이 낫다(이전에도 일시정지된 풀이라 사실상 나가지 않았다).

## 3. 검증

| 테스트 | 고정하는 것 |
|---|---|
| `SchedulingConfigTest` | 3스레드·`scheduling-`·단계·S-2 정책 / 브로커 스케줄러가 함께 있어도 `@Scheduled`가 `scheduling-` 스레드에서 돈다 / 종료 뒤 시각이 된 지연 작업은 실행되지 않는다 / 진행 중 작업은 비우기 단계 전에 끝난다 / `@Scheduled` 15종·`scheduler=` 지정 없음 |
| `ShutdownOrderTest` | 실제 배선(생성자 주입 + 브로커 스케줄러 자리)에서 수신기가 `taskScheduler`에 의존하지 않고 수신 중단이 웹 정지 뒤 / 재동기화 예약이 새 스케줄러에 걸리고 종료 때 취소 / 수신기 주입 타입 검사(`ObjectProvider`) |
| `ShutdownGraceBudgetTest` | 스케줄러 단계 = 웹 우아한 종료 단계(다르면 막히는 단계가 늘어 예산 +15초) |

결과: (PHASE 3에서 채움)

## 4. 배포

(PHASE 5에서 채움)

## 부록 - 정책 파일 반영할 문안 (`.claude/rules/domain-security-policy.md` "운영 설정")

이 작업 세션은 `.claude/`를 고칠 수 없어(권한 훅) 문안만 남긴다. 반영하면 이 부록은 지워도 된다.

1. "스케줄러 풀 3스레드"의 `열린 항목 (2026-11-22 발견, 미조치)` 문단 → **해소 (2026-12-02, M-10)**: `SchedulingConfig`가 `taskScheduler`(3스레드, `scheduling-`)를 만들어 `SchedulingConfigurer`로 `@Scheduled`에 명시적으로 붙인다(`TaskScheduler` 빈이 늘어도 옮겨 가지 않음). 직접 쓰는 곳은 `@Qualifier("taskScheduler")`, 수신기는 `ObjectProvider`로만. `SchedulingConfigTest`가 스레드명·15종을 고정. 상세 이 문서.
2. "우아한 종료 (B-3)" 순서 문구 앞에 "(종료 신호: 예약 스케줄러 새 실행 중단·지연 작업 취소) → 웹 서버 정지(진행 중 예약 작업 대기가 같은 단계에서 겹침)"를 넣는다.
3. B-3 "수용한 한계"에 새 항목 **예약 스케줄러 (2026-12-02 M-10·S-2)**: 스케줄러 단계를 비우기보다 낮추거나 따로 막히는 단계로 옮기지 말 것(예산 +15초), 수신기에 스케줄러를 직접 주입하지 말 것(수신 중단이 웹 종료 앞으로 당겨진다 - `ShutdownOrderTest` 실제 배선 검사). 기존 한계에서 "진행 중이던 예약 작업이 비운 뒤에 낸 알림은 잔여 3초 안에서만"과 S-2 문장은 지우고, "15초를 넘는 예약 작업은 단계 상한 뒤 계속 돌다 빈 파괴 때 인터럽트된다"를 더한다.
