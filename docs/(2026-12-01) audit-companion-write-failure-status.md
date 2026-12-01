# 기능 점검(B, 좁은 범위) - AI 말벗 검수 DB 쓰기 실패를 상태 API에 (AI #368)

- 날짜: 2026-12-01 / 대상: AI `main`·gosky 모두 0ecb67b (#368 포함, 다른 세션의 #369 배포로 12/01 00:48 KST 기동, 그 뒤 배포 없음) / DGX 사본 md5 일치
- 변경: `app/database/companion_base.WriteFailureCounter`, `ReviewStore.failures`(라우터 `_queue_for_review`가 셈), `RewriteCountStore.failures`(`record` 안), `CompanionStatus.reviewWriteFailures`·`countWriteFailures`
- 종합: **PASS** - 🔴·🟠·🟡 없음, #368 관련 🟢 1. 범위 밖 참고 1(날짜 의존 테스트).

## A. 세는 방식

| 곳 | 실패 | 성공 |
|---|---|---|
| 검수 쓰기 (`companion_router.py:297·299`) | `review_store.failures.failed()` 후 반환 | `succeeded()` |
| 고쳐 쓰기 횟수 (`rewrite_counts.py:83·85`) | `failed()` 후 반환 | `succeeded()` |

- `record`의 결과 목록이 비면 일찍 돌아가 연속 수를 건드리지 않는다. 다만 `_apply_followup_fixes`가 늘 `followup/checked`를 넣으므로 실제로는 타지 않는다.
- 경합: 연속 수를 잠금 안에서 올리고 그 값을 바로 지역 변수로 받는다. 스레드마다 받는 번호가 달라 같은 번호에 `ERROR`가 두 번 남거나 건너뛰지 않는다(코드로 확인, 재현 시도는 불필요).
- 상태 API는 말벗 키 없이 부르면 401이다. 값은 정수 둘뿐이다(원문·식별자 없음).
- BE `CompanionAiStatusClient`는 `readTree`로 `success`·`enabled`만 본다 - 새 필드 영향 없음.

## B. 운영 (gosky, 읽기 전용)

- 상태 API: `reviewWriteFailures` 0, `countWriteFailures` 0.
- 로그: `[COMPANION-DB-WRITE]` 0, `[COMPANION-REVIEW] add failed` 0, `[COMPANION-REWRITE-COUNT] record failed` 0.
- "기동 이후" 값이라 재시작하면 0으로 돌아간다 - 응답 설명(`/companion/status` description)과 AI 팀 문서에 적혀 있다.

## C. 테스트

| 변이 (DGX 사본, 끝난 뒤 md5로 원복 확인) | 결과 |
|---|---|
| 연속 실패마다 ERROR | 잡힘 |
| `succeeded`가 연속 수를 초기화하지 않음 | 잡힘 |
| 검수 성공 때 `succeeded` 빼기 | **살아남음** (Y-1) |

gosky 이미지로 0ecb67b 전체 pytest(일회용 컨테이너): **5,802 통과**, 실패 2건.
- `test_clip_encoder` 1건: 원래 있던 `pgrep` 환경 문제.
- `test_reservation_date_choices::test_reservation_choice_label_uses_readable_date`: 예약 영역의 날짜 의존 테스트(Y-2). #368과 관계없다.

## 이슈

| 등급 | ID | 내용 | 위치 | 제안 |
|---|---|---|---|---|
| 🟢 | Y-1 | 검수 쓰기가 성공했을 때 연속 실패 수를 초기화하는지 지키는 테스트가 없다 (빼도 테스트 통과) | `tests/test_review_store.py` | 실패 몇 번 뒤 성공한 턴이 `review_store.failures.consecutive`를 0으로 만드는지 보는 테스트 |
| 참고 | Y-2 | (범위 밖 - 예약) 테스트가 예약 날짜를 2026-12-01로 고정해 두어, 그날 실행하면 라벨이 "12월 1일(화)" 대신 "오늘"이 되어 실패한다. 다른 날에는 통과 | `tests/test_reservation_date_choices.py` | 예약 담당 세션에 전달 - 오늘 날짜에 맞춰 상대 날짜로 만들거나 "오늘" 분기를 따로 검사 |

## 판단

#368은 의도대로 동작하고 운영 값도 깨끗하다. Y-1은 테스트 한 개라 다음 말벗 AI 수정 때 함께 넣으면 된다.

## 조치 (12/01, AI #370 `23f1c1e` - 테스트만, 배포 없음)

- Y-1: 검수 쓰기 실패 뒤 성공한 턴이 연속 실패 수를 0으로 만드는지 보는 테스트. 점검 때 살아남은 변이(검수 성공 때 `succeeded()` 빼기)를 이제 잡는다.
- Y-2: 예약 선택 라벨 테스트에서 `reservation_common.datetime`을 고정(11/20)하고, 예약 날짜가 오늘이면 "오늘"이 되는 경우를 테스트로 더했다. 예약 코드 동작은 바꾸지 않았다. `TZ=America/Los_Angeles`로 돌려도 통과.
- 말벗·검수·예약 테스트 1,554 통과(실패 2 `av` 환경). 운영 코드가 바뀌지 않아 gosky 재시작·배포는 하지 않았다(다음 AI 배포 때 함께 올라간다).
