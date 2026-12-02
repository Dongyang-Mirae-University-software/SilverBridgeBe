# 영향 범위 점검(C) - 예약 작업 전용 스케줄러 (BE #532, `37baeba0`)

- 날짜: 2026-12-02 / 기준: dev `d3bc2e0a` / 근거: `docs/(2026-12-02) fix-scheduler-pool.md`
- 종합: **조건부 PASS** - 🔴·🟠 없음, 🟡 1(M-1 동시 실행 여유가 줄었다), 🟢 3

## 변경점과 불변식

바뀐 것은 세 가지다.
- `TaskScheduler` 빈이 1개에서 2개가 됐다: `taskScheduler`(`ScheduledTasksScheduler`, 감싼 빈)와 `messageBrokerTaskScheduler`.
- `@Scheduled`·AI 수신 재접속·카메라 끊김 유예가 도는 풀이 브로커 풀(CPU 수)에서 3스레드 풀로 바뀌었다.
- 종료 단계 `SCHEDULED_TASKS`(대기 5초)가 새로 생겼다.

| 불변식 | 판정 | 근거 |
|---|---|---|
| ① `TaskScheduler`·실행기를 쓰는 곳은 의도한 풀을 이름으로 받는다 | **PASS** | `@Async` 26곳은 모두 실행기 이름을 적었다. `TaskScheduler` 주입 2곳(`AiLiveStreamSubscriber:103`, `CameraLinkLostNotifier:71`)은 `@Qualifier(TASK_SCHEDULER)`, `Executor` 주입 2곳(`CameraLinkLostNotifier`, `LiveAnalysisBroadcaster`)도 `@Qualifier`. 이름 없는 주입은 없다(`AdminAiStatusService`는 자체 가상 스레드 실행기) |
| ② 예약 작업 스케줄러는 `Executor`·`AsyncTaskExecutor` 후보가 아니다 | **PASS** | 감싼 빈은 `TaskScheduler`만 구현한다(`SchedulingConfigTest`). Boot가 타입으로 실행기를 고르는 곳 세 군데를 확인했다: WebSocket 메시징(`AsyncTaskExecutor`가 하나면 채널 실행기로 씀), `TaskExecutionAutoConfiguration`(`Executor` 빈이 없을 때만 `applicationTaskExecutor`를 만듦), `@Async` 기본 실행기. 어느 쪽에도 잡히지 않는다. 통합 테스트는 채널 실행기가 `ThreadPoolTaskExecutor`인지 확인한다. 그래서 나중에 `ThreadPoolTaskScheduler`를 빈으로 하나 더 만들어 그것이 끌려가도 실패한다 |
| ③ 종료 순서(웹 → 수신 중단 → 예약 작업 → 비우기 → 0단계)와 예산 < 100초 | **PASS** | `ShutdownOrderTest`(단계 값)와 `ShutdownGraceBudgetTest`(96초)가 고정한다. 감싼 빈은 `ContextClosedEvent`·`stop(callback)`·`destroy`를 안쪽 풀에 그대로 넘긴다. 컨텍스트가 닫히면 주기형 예약은 취소되고, 그 뒤 재접속·끊김 유예를 예약하면 `RejectedExecutionException`이 난다. 이것은 전에 쓰던 브로커 스케줄러도 같았다(같은 기본 플래그). 수신기는 `stop()`에서 `shuttingDown`을 세운 뒤에는 재접속을 예약하지 않는다 |
| ④ 3스레드로 15종 + AI 재접속·재동기화·끊김 유예가 밀리지 않는다 | **조건부** | 아래 M-1 |

## 동시 실행 계산 (M-1)

- **전 풀 크기**: 브로커 풀 = CPU 수. 실측으로 gosky 12, vkcs 8이었다. 정책 문서 B-1은 "기본 1스레드를 3으로 늘린다"를 전제로 썼지만, 실제로는 **12·8에서 3으로 줄었다.** #532 계획 단계(PHASE 0)에서 이 비교를 하지 않았다.
- **예약 작업은 15종**이다(fix 문서의 "23곳"은 주석까지 센 숫자라 틀렸다).
  - AI를 부르는 작업: 말벗 마감(5분 cron, 1회 최대 10건 × 호출 90초 = **최대 15분**, 첫 실패에서 중단), 탈퇴 삭제 재시도(매시 35분, 최대 50건 × 10초 = **최대 8분 20초**, 첫 실패에서 중단).
  - 나머지 13종은 DB·파일만 쓰는 짧은 작업이다: 복약 1분, 판정 재촉 5분, 탈퇴 스윕 10분, 클립 고아 파일 매시, 일일 정리 8종(03:00~05:00, 5분 간격).
- **최악 겹침**: AI가 느리지만 응답은 하는 경우, 말벗 마감과 탈퇴 삭제 재시도가 2스레드를 길게 잡는다. 그러면 남은 1스레드로 복약·재촉·스윕과 AI 재접속·재동기화·끊김 유예 타이머가 줄을 선다.
  - 재접속이 기다리는 시간은 짧은 DB 작업 한두 건 길이라 멈추지는 않는다.
  - 하지만 AI가 느린 시점은 AI 화재 수신이 끊겨 재접속이 필요한 시점과 겹치기 쉽다.
  - AI가 아예 응답하지 않으면 두 작업 모두 첫 실패에서 멈춰 90초·10초로 끝난다.
- 판정: **🟡 M-1**. 정확성 문제는 아니고 여유가 줄었다. 화재 신호 재접속이 같은 풀에 있어 그대로 두기 어렵다.

## 이슈

| 등급 | ID | 내용 | 제안 |
|---|---|---|---|
| 🟡 | M-1 | 예약 풀이 실효 12·8에서 3으로 줄었다. AI가 느릴 때 AI를 부르는 예약 작업 2종이 2스레드를 길게 잡아, AI 재접속·재동기화가 남은 1스레드를 다른 작업과 나눠 쓴다 | 둘 중 하나: (a) AI 수신 재접속·재동기화·끊김 유예를 **빈이 아닌 단일 스레드 전용 스케줄러**로 분리(기존 클라이언트 마감 스레드와 같은 방식, 예약 작업과 경쟁하지 않음), (b) `pool.size`를 5로 올림(AI 작업 2 + 짧은 작업 + 재접속 여유). **권장은 (a)**. 종료는 수신기 `stop()`에서 함께 닫고 0초 훅으로 등록한다 |
| 🟢 | L-1 | 클라이언트 9곳의 주석이 "`TaskScheduler` 빈이 늘면 `@Scheduled`가 옮겨 간다 / Boot 기본 스케줄러가 물러난다"는 지금은 틀린 이유를 적고 있다(`@Scheduled`는 이제 이름으로 고른다). 빈으로 만들지 말라는 결론은 여전히 맞다 - 이제 이유는 "`ThreadPoolTaskScheduler`는 `AsyncTaskExecutor`라 STOMP 채널 실행기로 끌려간다" | 주석 문구만 바꿈 |
| 🟢 | L-2 | `fix-scheduler-pool.md`·progress·PR 본문의 "`@Scheduled` 23곳" | "15종"으로 정정(이 문서로 갈음, fix 문서는 고친다) |
| 🟢 | L-3 | `TaskScheduler`를 `@Qualifier` 없이 새로 주입하면, 빈이 둘이라 기동 실패나 다른 풀 배정으로 드러나기 전에 막을 가드가 없다 | 소스 검사 테스트(생성자 파라미터 `TaskScheduler`에 `@Qualifier(SchedulingConfig.TASK_SCHEDULER)` 필수, `LogRawExceptionGuardTest` 방식) |

- 점검 S-2(cron 1회분이 종료 구간에 시작)는 그대로 수용한다. 종료 구간에 말벗 마감 cron이 시작해도 0단계 뒤 Redis·DB 오류는 첫 실패에서 멈추고, 대화는 다음 기동 뒤 주기에 다시 닫힌다.

## 테스트로 고정할 것 (PHASE C)

- L-3 가드 테스트(위).
- M-1을 (a)로 고치면 수신기 재접속이 예약 풀이 아닌 전용 스레드에서 도는지 단위 테스트, 그리고 `SchedulerWiringFullIntegrationTest`의 주입처 기대값을 갱신.
- 예약 작업 수를 고정하는 테스트(15종, 새로 늘면 풀 크기 재검토 안내) - `application.yaml` 주석의 "추가하면 다시 볼 것"을 기계적으로 바꾼다.

## 수정 커밋 메시지 초안 (실행은 "시작해")

```
fix: AI 수신 재접속을 전용 스레드로 분리 (#532 영향 범위 점검 M-1)

- 예약 풀이 실효 12·8스레드에서 3으로 줄어, AI가 느릴 때 말벗 마감·탈퇴 삭제 재시도가 2스레드를 잡으면
  AI 화재 수신 재접속·재동기화·카메라 끊김 유예가 남은 1스레드를 나눠 썼다
- 수신기·끊김 알림은 빈이 아닌 단일 스레드 스케줄러를 쓰고 수신기 stop()에서 닫는다(0초 종료 훅)
- TaskScheduler 주입은 @Qualifier 필수(가드 테스트), 클라이언트 주석 9곳의 이유 정정, @Scheduled 15종 고정
```

## 조치 (2026-12-02, 사용자 "전부 반영")

| ID | 조치 |
|---|---|
| M-1 | `domain/anomaly/client/AiStreamTaskScheduler` 신설(1스레드 `ai-stream-`, 데몬, `TaskScheduler`만 구현 - 실행기 후보 아님). 수신기·`CameraLinkLostNotifier`가 `@Qualifier(AiStreamTaskScheduler.BEAN_NAME)`로 받는다. 종료 단계에 끼지 않는다(수신기 `stop()`이 재동기화 취소·연결 닫기 → 끊김 유예 타이머도 그때 모두 취소), 빈 파괴 때 기다리지 않고 닫는다(0초 훅, 예산 무변경 96초) |
| L-1 | 클라이언트 9곳 주석의 이유를 "실행기·스케줄러 빈은 Boot가 타입으로 골라 쓰는 곳(STOMP 채널 실행기 등)에 끌려갈 수 있다"로 정정 |
| L-2 | fix 문서·정책 문서 정정(점검 때 반영) |
| L-3 | `TaskSchedulerWiringGuardTest` - `TaskScheduler` 주입은 `@Qualifier` 필수, `@Scheduled` 15종 고정 |

- 테스트: `AiStreamTaskSchedulerTest`(전용 스레드·실행기 후보 아님·파괴 후 거부), `SchedulerWiringFullIntegrationTest` 주입처 기대값을 `aiStreamTaskScheduler`로, `ShutdownGraceBudgetTest` 0초 훅 목록에 추가.
- 결과·배포는 `docs/progress.md`.
