# 종료 신호 뒤 예약 작업 1회분 취소 - 점검 S-2 (2026-12-02)

근거: `(2026-11-22) audit-shutdown-order.md` S-2, `(2026-12-02) fix-scheduler-pool.md` "종료 동작"의 남은 항목, `(2026-11-28) audit-full-2026-11-end.md` M-10.
진행 방식: M-10의 다른 구현 PR #533은 닫고(dev의 #532 구현 유지 - 사용자 결정), S-2만 dev 설계 위에 옮겼다.

## 문제

`@Scheduled(cron=...)`은 "다음 1회"를 지연 작업으로 걸어 두는 방식이다. `ThreadPoolTaskScheduler` 기본값(`executeExistingDelayedTasksAfterShutdown=true`)이면 종료 신호로 실행기를 닫은 뒤에도 그 1회분이 시각이 되면 돈다. 종료 구간(최대 96초)에 시각이 된 cron(말벗 질문 안내·일일 정리 등)이 예약 작업 단계(5초 대기)를 지난 뒤 시작해 알림 비우기·Redis 정지(0단계)와 엇갈릴 수 있었다.

#532 때 이 값을 끄지 못한 이유는 AI 재접속 예약·카메라 연결 끊김 유예 타이머가 같은 풀에 있었기 때문이다. #534가 그 둘을 `AiStreamTaskScheduler`(1스레드)로 옮겨, 이제 예약 작업 풀에만 걸 수 있다.

## 변경

| 파일 | 내용 |
|---|---|
| `global/config/ScheduledTasksScheduler` | 생성자에서 안쪽 풀에 `setExecuteExistingDelayedTasksAfterShutdownPolicy(false)`(초기화 전). 클래스 주석의 종료 설명 갱신 |
| `SchedulingConfigTest` | 종료 신호 뒤 시각이 된 지연 작업이 돌지 않음 + 대조(정책 없는 기본 풀은 돎) |

주기형(fixedDelay·fixedRate)은 전부터 닫힐 때 취소됐다(기본값). `AiStreamTaskScheduler`·브로커 스케줄러는 바꾸지 않았다.

## 바뀌지 않는 것

종료 단계와 대기(`SCHEDULED_TASKS`, 5초), 종료 예산 96초 < `stop_grace_period` 100초, 종료 훅 목록(새 훅 없음), 작업 시각·주기, 스레드 구성(`scheduling` 3·`ai-stream` 1).

## 수용한 한계

종료 구간에 시각이 된 cron 1회분은 실행되지 않는다. 다음 기동 뒤 다음 회차에 돈다 - 말벗 질문 안내 1회가 빠질 수 있고, 일일 정리는 다음 날로 밀린다(배포가 그 시각과 겹칠 때만).

## 검증

| 항목 | 결과 |
|---|---|
| `./gradlew test`(config 패키지 16클래스, `SchedulingConfigTest` 8건) | 통과 |
| `./gradlew build -x test` | 통과 |
| 전체 단위 테스트(`./gradlew test`, 380클래스) | 통과, 실패 0 |
| vkcs-linux 통합 테스트(브랜치 `4ba43bf6`, FullContext 포함) | 통과(2분 19초) |

## 배포

- PR #536 머지 `aeee1153`. vkcs: CD success(배포 전 통합 테스트 포함), 컨테이너 재기동·ERROR 0·AI WS 연결.
- gosky dev(`dmu-dev-api`만, prod 무변경): **2026-12-02 13:16 KST** 재빌드(13:16:02~13:16:24), healthy·기동 9초·ERROR 0·AI WS 연결, 스레드 `scheduling` 3·`ai-stream` 1. dangling 이미지 정리 0B, 디스크 83%(전후 같음).

## 정책 파일에 반영할 문안 (상위 세션 몫)

`domain-security-policy.md` "운영 설정" B-3 "수용한 한계"의 S-2 문장을 다음으로 바꾼다:
"점검 S-2는 해소했다(2026-12-02): 예약 작업 풀(`ScheduledTasksScheduler`)은 종료 신호 뒤 이미 걸린 cron 1회분을 실행하지 않는다(`executeExistingDelayedTasksAfterShutdown=false`). AI 재접속·끊김 유예 타이머는 `AiStreamTaskScheduler`에 있어 영향이 없다 - 이 정책을 그 풀에 걸지 말 것."
