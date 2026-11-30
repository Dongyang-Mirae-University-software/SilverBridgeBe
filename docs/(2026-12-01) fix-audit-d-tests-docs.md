# 전체 점검 D(11-28) 후속 - 테스트·문서 묶음 (M-9·M-11·주석·정책 문서)

- 날짜: 2026-12-01
- 근거: `docs/(2026-11-28) audit-full-2026-11-end.md` 🟡 M-9·M-11, "문서 낡음" 표(BE 몫)
- 원칙: **운영 동작 변경 없음** - 테스트·주석·Javadoc·정책 문서만 바꿨다. 응답·로그 출력·스케줄·발송 동작은 그대로다.

## PHASE 0 - 전제와 실제가 다른 점

| 항목 | 점검 문서 | 실제 (12-01 dev) |
|---|---|---|
| M-9 교집합 | 고정 없음 | 불일치(빈 목록·쿼리 없음)는 이미 고정, **일치(묶음 안의 종류 → 그 종류 하나)** 만 빠져 있었다 |
| M-9 잘못된 type | HTTP 테스트 없음 | 맞음. 400 코드는 `INVALID_INPUT`(`GlobalExceptionHandler.handleTypeMismatch`) |
| M-11 | 12곳 | 12개 파일(17문장) 맞음 + **목록 밖 5곳 추가 발견**: `AdminUserService`·`UserController`(영구 삭제 재시도), `MedicationMissedAlertService`·`MedicationReminderService`(발송 루프), `SosNotificationListener`(이미 `GUARDED`지만 스택 로그는 L-S2-6 의도) |
| 가드 형식 | - | `GUARDED`는 `getMessage()` 금지 목록뿐 - 예외 객체(`, e)`)를 넘기는 로그는 어디서도 검사하지 않았다 |
| yaml 스케줄러 주석 | "11종" | 97행은 이미 "= 15종", 91행 머리말만 낡음 |
| yaml 종료 주석 | 88초 | 맞음(수신 중단 3초 누락, 실제 91초) |
| 나머지 문서 낡음 5건 | - | 모두 코드로 확인(아래 변경 표) |

## 변경 파일

| 파일 | 내용 |
|---|---|
| `UserNotificationServiceTest` | 교집합 테스트 1건 (MEDICATION + MEDICATION_MISSED → 그 종류 하나만 조회) |
| `UserNotificationControllerHttpTest` (새) | 실제 HTTP 바인딩: 모르는 `type` → 400 `INVALID_INPUT`·서비스 미호출 / 올바른 묶음·종류 전달 |
| `LogRawExceptionGuardTest` | `exception_objects_are_logged_only_in_allowed_files` - 전 `src/main` 파일에서 catch 변수를 로그 마지막 인자로 넘기는 곳을 찾아 **허용 목록(파일 → 사유) 18곳**과 양방향 대조(목록 밖 = 실패, 더는 안 넘기는 목록 항목 = 실패). 허용 위치 16개 파일을 `GUARDED`(`getMessage()` 금지)에도 더했다 |
| `application.yaml` | 종료 예산 주석 88 → 91초(AI 화재 수신 중단 3초 추가), 스케줄러 머리말 "15종(2026-11-21 현행), 10-31 기준 11종" |
| `CompanionMoodDays` | Javadoc "턴 기록이 없는 대화" → "판정된 턴이 하나도 없는 대화(옛 대화 또는 모두 판단 보류)" |
| `policy-notification.md` | `MEDICATION_MISSED`는 `EnumSet.of(FCM, EMAIL)` 직접 선언(문자·알림톡 없음) / 어르신 호칭은 `ElderName` 한 곳("어르신님" 금지) |
| `policy-auth.md` | 카카오 탈퇴 확인 "탈퇴" 또는 "회원탈퇴" |
| `policy-connection.md` | 강제 연결이 PENDING을 승격하면 요청 때의 `relation`·`wardRelation` 유지 |
| `policy-companion.md` | 하루 기분 한 표 규칙 표현 정정(Javadoc과 같음) |

M-11 방법은 **A안(허용 목록 테스트, 운영 코드 무변경)** - 사용자 승인(12-01). 발송 루프 3곳은 디스패처가 채널·설정·수신자 예외를 안에서 막아 밖으로 오는 것이 내부 DB·로직 오류뿐이라 허용 사유로 적었다. `GlobalExceptionHandler`의 `UnhandledException` 스택은 catch 변수가 아니라 처리기 매개변수라 이 검사 대상이 아니다(테스트 주석에 적음).

## 바뀌지 않는 것

응답 본문·상태 코드, 로그 출력(문구·인자), 스케줄 시각·주기, 알림 대상·채널·발송 동작, DB·마이그레이션. 통합 테스트는 돌리지 않았다(JPQL·마이그레이션 변경 없음).

## 테스트

- 대상 3클래스: 18건 통과.
- 변이(확인 뒤 되돌림):
  - M1 교집합 → 묶음 전체(`types = EnumSet.of(type)` 제거): 2건 실패 - 새 교집합 테스트 + 기존 `목록_종류_필터`
  - M2 잘못된 type 무시(문자열로 받고 버림): HTTP 테스트 2건 실패
  - M3 허용 목록 밖 위치(목록에서 `SosAnonymizeScheduler` 제거): 가드 1건 실패
- `./gradlew build --no-daemon`(테스트 포함): `BUILD_EXIT=0`, 단위 테스트 2969건 · 실패 0 · 오류 0 · 건너뜀 22.
