# 기능 점검(B, 가장 좁은 범위) - AI 화재 수신 재접속 전용 스케줄러 (BE #534, `e6c5e74e`)

- 날짜: 2026-12-02 / 기준: dev `366b914c`
- 종합: **PASS** - 🔴·🟠·🟡 없음, 🟢 2. 재접속 경로는 배포 뒤 끊김이 없어 **운영 미검증**이다.

## A. 동작 경로

| 경로 | 판정 | 근거 |
|---|---|---|
| 재접속 `connect()` | PASS | `StandardWebSocketClient.execute`는 비동기라 전용 스레드는 요청 순간만 쓴다. 핸드셰이크(5초 제한)는 클라이언트 자체 스레드에서 돌고, 실패하면 다시 전용 스케줄러에 백오프 재접속을 건다 |
| 재동기화 `resync()` | PASS (🟢 L-1) | `list` 전송은 `sendMessage` 블로킹 전송이다. 상대가 받지 않으면 Tomcat 기본 전송 제한(20초)까지 전용 스레드를 잡을 수 있고, 그동안 재접속·끊김 유예 타이머가 최대 20초 밀린다. #532 이전 공용 풀에서도 같았고, 오래 수신이 없으면 `closeIfStale`이 연결을 닫는다 |
| 끊김 유예 `onLost` | PASS | 타이머는 발송을 알림 풀로 넘기기만 한다(짧음) |
| 종료 | PASS | `stop()`이 `shuttingDown`을 세우고 재동기화를 취소한 뒤 연결을 닫는다. 백오프 중 걸려 있던 재접속이 종료 구간에 실행돼도 `connect()`가 `shuttingDown`에서 돌아온다. 빈 파괴 때 `shutdown()`(대기 없음)이 남은 예약을 버린다. 데몬 스레드라 JVM 종료를 막지 않는다 |
| 종료 전 웹 종료 구간 | PASS(개선) | 감싼 안쪽 풀이 빈이 아니라 `ContextClosedEvent` 조기 종료를 받지 않는다. 그래서 웹 종료 구간에 AI 연결이 끊겨도 재접속을 다시 걸 수 있다. 전 브로커 스케줄러에서는 그 순간 예약이 `RejectedExecutionException`이었다 |
| 기동 실패 | PASS | 생성자에서 `initialize()`만 하고 스레드는 첫 작업 때 생긴다. 컨텍스트 실패 시 만들어진 싱글턴의 `destroy()`가 불리고, 데몬이라 남아도 종료를 막지 않는다 |

## B. 운영 (읽기 전용, 배포 뒤 30분)

| 서버 | 스레드 `ai-stream`/`scheduling`/`MessageBroker` | AI WS 끊김·접속 실패 | 연결됨 | ERROR |
|---|---|---|---|---|
| gosky dev | 1 / 3 / 2 | 0 | 1(기동) | 0 |
| vkcs | 1 / 3 / 2 | 0 | 1(기동) | 0 |

끊김이 없어 재접속이 실제로 일어난 기록은 없다. 일부러 AI 서버를 끊지 않았다.

## C. 테스트·변이 (임시 사본, 서버·저장소 무변경)

| 변이 | 잡는 테스트 | 결과 |
|---|---|---|
| `AiStreamTaskScheduler`가 `ThreadPoolTaskScheduler`를 상속(실행기 후보가 됨) | `AiStreamTaskSchedulerTest.notAnExecutorCandidate` | 실패로 잡힘 |
| `@Scheduled` 하나 추가(짧은 이름) | `TaskSchedulerWiringGuardTest.scheduledJobCount` | 실패로 잡힘(16 ≠ 15) |
| `@org.springframework.scheduling.annotation.Scheduled(` 정규 이름으로 추가 | 같은 테스트 | **못 잡음**(🟢 L-2) |
| 수신기 `@Qualifier`를 예약 풀 이름으로 바꿈 | `SchedulerWiringFullIntegrationTest.주입처`(통합 테스트, CD가 배포 전 실행) | 코드상 잡힘(실행은 생략 - vkcs 전용) |

- 참고: 처음 짧은 이름 변이가 통과한 것은 Gradle 빌드 캐시 때문이었다. 정규 이름 변이와 바이트코드가 같아 직전 결과를 재사용했다. `--rerun-tasks`로 실패를 확인했다. 소스 문자열을 읽는 가드 테스트는 바이트코드가 바뀌지 않는 변경(주석 등)에서 캐시 결과를 쓸 수 있다는 점을 기억할 것.

## 이슈

| 등급 | ID | 내용 | 제안 |
|---|---|---|---|
| 🟢 | L-1 | 재동기화의 블로킹 전송이 막히면 전용 스레드를 최대 20초(Tomcat 기본) 잡아 재접속·끊김 유예가 그만큼 밀린다(#532 전과 같음) | 수용. 필요해지면 전송 제한을 줄이거나 재동기화를 별도 스레드로 |
| 🟢 | L-2 | 가드가 정규 이름 `@org.springframework.scheduling.annotation.Scheduled(`를 세지 않는다 | 수용(프로젝트에 그런 표기 없음). 고친다면 정규식에 `(?:org\.springframework\.scheduling\.annotation\.)?` |

수정 커밋 초안: 없음(🟢만, 수용).

## 조치 (2026-12-02, 사용자 "전부 반영")

| ID | 조치 |
|---|---|
| L-1 | AI WS 클라이언트에 블로킹 전송 제한 5초(`org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT`, **Long**)를 넣었다. 재동기화·구독 전송이 막혀도 전용 스레드를 최대 5초만 잡는다(전 20초). Tomcat은 이 값을 Long일 때만 읽고, 다른 타입이면 조용히 기본 20초로 간다(`WsRemoteEndpointImplBase.getBlockingSendTimeout`). 접속 설정의 값은 세션으로 복사된다(`WsSession`). 타입은 `AiLiveStreamClientPropertiesTest`가 고정한다 |
| L-2 | 가드 정규식이 정규 이름 `@org.springframework.scheduling.annotation.Scheduled(`도 센다. 패턴 단위 테스트(짧은 이름·정규 이름·주석)를 추가했다 |
