# (2026-12-01) 전체 점검 D 후속 - FE 작은 묶음 + "AI 기분 체크" 표기

- 근거: `docs/(2026-11-28) audit-full-2026-11-end.md` 🟡 M-12·M-13, 🟢 FE 항목(`ANOMALY_DETECTED_SELF` 아이콘, 서비스워커 예비 제목)
- 추가 범위(사용자 결정 12-01): FE에서 사용자에게 보이는 "안부 말벗"을 "AI 기분 체크"로
- FE PR: [#374](https://github.com/Dongyang-Mirae-University-software/SilverBridgeFe/pull/374) → `develop` 머지 커밋 `0342ee3`
- gosky: FE dev(`silver-bridge-fe-dev-web`, 소스 마운트 `next dev`) `develop` pull, 컴파일·로그 오류 없음. prod 미반영(지시 없음)

## PHASE 0 - 문서 전제와 실제

| 항목 | 문서 | 실제(`319e585`) |
|---|---|---|
| M-12 소리 순서 | 중복 제거보다 먼저 재생 | 사실 |
| M-12 중복 제거 | (언급 없음) | `getNotificationDedupeKey`에 `COMPANION_PROMPT` 키가 없어(BE data `type`·`slot`(·`test`)) 거르지 않았다 - 순서만 바꿔서는 안 고쳐짐 |
| M-12 경로 | 토큰 2개·탭 여러 개 | 토큰 2개 → 한 탭 `onMessage` 2회. 탭 여러 개 → Firebase SW가 창마다 전달, 탭마다 중복 기록이 따로라 탭 수만큼 재생. SW는 소리 없음(시스템 알림은 시간대 `tag`로 1장) |
| M-13 | 시계 되돌림 시 초기값보다 커짐, reset·언마운트 테스트 없음 | 사실 |
| `ANOMALY_DETECTED_SELF` | 기본 아이콘 | 푸시 data `type`은 BE가 `ANOMALY_DETECTED` 유지 → 토스트·시스템 알림 정상. **알림함 목록**(`item.type`)에서만 기본 아이콘 |
| SW 예비 제목 | "안부 말벗" | 글자는 다르나 BE가 data에 `title`을 항상 실어(`FcmService.pushData`) 화면 영향 없음 |

## 변경 (커밋 4개)

| 커밋 | 파일 | 내용 |
|---|---|---|
| `fix: 말벗 질문 소리를 중복 알림 거른 뒤에 재생` | `PushNotificationListener.tsx`, `.browser.test.tsx` | `COMPANION_PROMPT:slot` / `COMPANION_PROMPT:test:slot` 중복 키(SW `getTag`와 같은 규칙) + 재생을 중복 제거 뒤로 |
| `fix: 인증번호 타이머가 처음 시간보다 커지지 않게` | `src/hooks/useTimer.ts`, `useTimer.browser.test.tsx` | `Math.min(initialTime, …)`, 시계 되돌림·reset·언마운트 정리 테스트 |
| `fix: 본인 이상감지 알림 아이콘 추가` | `PushNotificationListener.kind.ts`, `public/push-sw-logic.js`, `.kind.test.ts` | 종류 표에 `ANOMALY_DETECTED_SELF: 'anomaly'` |
| `fix: 안부 말벗 표기를 AI 기분 체크로 통일` | 아래 표 | 사용자 노출 문구만 |

### "안부 말벗" → "AI 기분 체크" (사용자 노출)

| 위치 | 전 → 후 |
|---|---|
| `ward/companion/page.tsx` 메타·`PageLayout` 제목 | 안부 말벗 → AI 기분 체크 |
| `WardCompanionContent.tsx` 테스트 시작 제목·`aria-label` | 안부 말벗(테스트) → AI 기분 체크(테스트) |
| `constants/dashboard.ts` 테스트 계정 메뉴 | 안부 말벗 → AI 기분 체크 |
| `notificationTypeOptions.ts` 알림 종류 4개 | 안부 말벗 위험 신호·위험 누적·기분 변화·시간 → AI 기분 체크 … |
| `AuthShell.tsx` 로그인 기능 소개 | AI 안부 말벗 → AI 기분 체크 |
| `AdminAiStatsContent.tsx` 탭·로딩·오류·`aria-label` | AI 안부 말벗 → AI 기분 체크 (탭: "AI 기분 체크 · 정서 분석") |
| `AdminDashboardContent.tsx` 서비스 상태 카드·요약 카드 | 안부 말벗 · 기분 분석 → AI 기분 체크 / AI 안부 말벗 · 정서 분석 → AI 기분 체크 · 정서 분석 |
| `public/push-sw-logic.js` `COMPANION_PROMPT` 예비 제목 | 안부 말벗 → 질문이 도착했습니다(BE 제목과 같음, 본문에 기능 이름 없음) |

- 남김(전체 grep 31건/23파일): 모두 코드 주석·테스트 이름. 사용자 노출 "안부 말벗" 0건.
- ~~남김~~ → **FE #375 `82d26c7`로 조치(12-01 사용자 지시)**: 말하는 쪽 이름 "말벗" - 오류 안내("지금은 말벗과 이야기할 수 없어요", "말벗 대답이 늦어요"), 마이크 안내, 보호자 대화 기록의 화자 `srOnly` "말벗". BE는 말하는 쪽을 "AI"로 바꿨다(BE #531).

## 바뀌지 않는 것
- 알림 수신·표시 순서, 토스트 문구, 다른 종류의 소리·아이콘·이동 화면
- 인증번호 만료 판정(서버), 시니어 화면 글자 크기
- 같은 시간대 테스트 안내를 8초 안에 다시 받으면 두 번째는 토스트·소리 생략(정각 안내 영향 없음)
- 탭 여러 개가 열려 있으면 탭마다 소리 - A안(사용자 승인)으로 열림(낮음)

## 테스트
- 기준선(`319e585`): lint 0 errors·1 warning, build 통과
- `npm run lint`: 0 errors, 1 warning(기존 `AnomalyClipModal.tsx:116`)
- `npm test`: Test Files 83 passed (83) · Tests 766 passed (766)
- `npm run test:browser`: Test Files 76 passed (76) · Tests 935 passed (935)
- `npm run build`: 통과
- FE 저장소에는 CI 워크플로가 없다(#373·#374 모두 checks 없음) - 로컬 결과로 갈음

| 변이(확인 뒤 되돌림) | 결과 |
|---|---|
| 소리를 중복 제거 앞으로 | 실패(잡힘) |
| `COMPANION_PROMPT` 중복 키 제거 | 실패(잡힘) |
| `Math.min` 제거 | 실패(잡힘) - 처음엔 `toHaveTextContent('05:00')`가 그리기 전 화면·부분 일치("15:00")로 통과해 `act` 뒤 정확 비교로 고침 |
| 언마운트 `visibilitychange` 정리 제거 | 실패(잡힘) |
| `ANOMALY_DETECTED_SELF` 종류 제거 | 실패(잡힘) |

## 점검 제안
공용 규칙을 바꾸지 않았으므로 별도 점검은 필요 없다.
