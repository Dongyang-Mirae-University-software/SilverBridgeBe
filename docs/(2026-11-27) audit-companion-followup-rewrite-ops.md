# 기능 점검(B, 운영 로그) - AI 말벗 꼬리질문 고쳐 쓰기 기본 켬 이후 실사용 대화

- 날짜: 2026-11-27 14:47 KST / 대상: gosky AI 4cf37e8 (마지막 기동 11/27 05:40 UTC = 14:40 KST), `.env`에 두 스위치 키 0개(코드 기본값 켬)
- 종합: **판정 보류 - 데이터 없음.** 고쳐 쓰기를 켠 11/27 09:19 KST 이후 BE를 거친 말벗 턴이 0건이다. 실사용 대화가 쌓인 뒤 이 문서의 절차로 다시 본다.

## A. 고쳐 쓰기 횟수 (gosky AI 로그)

- 마지막 기동(14:40 KST) 이후 턴 응답 0, 고쳐 쓰기 로그 0, 원문이 섞인 고쳐 쓰기 로그 줄 0.
- 오늘 앞선 재시작 다섯 번의 로그는 컨테이너를 새로 만들 때 사라져 셀 수 없다. 그 사이 대화는 배포 확인용 시험 대화(AI에 직접 보냄, 지움)뿐이었다.

## B. 고쳐 쓴 문장의 질 (BE dev DB `companion_turn`, 읽기 전용, 개수만)

| 기간 | 턴 | 동의 저장(`bot_text`) | 틀 질문 꼴 |
|---|---|---|---|
| 11/27 09:19 이후 | 0 | 0 | 0 |
| 11/20~11/26 하루 평균 | 6.9 | 6.9 | - |

- 최근 대화가 있었던 날은 11/24(대화 4개, 모두 테스트 대화)이다. 10턴 미만이라 B는 건너뛴다.

## C. 부작용 신호

- 켠 뒤 대화가 없어 비교할 수 없다.

## 다시 볼 때

- **시점**: 실사용(테스트 아닌) 대화가 하루 수십 턴 이상 며칠 쌓인 뒤. 그 전에 AI를 다시 재시작하면 로그가 사라지므로, 재시작 직전에 고쳐 쓰기 로그 횟수를 세어 두거나 BE DB 기준으로 본다.
- **A (11/27 AI #364부터)**: 날짜별 횟수가 검수 DB에 남아 재시작해도 사라지지 않는다. gosky 에서
  `docker exec silverbridge-ai-server python -c "..."`로 `GET http://127.0.0.1:6017/companion/ops/rewrite-counts?from=YYYY-MM-DD&to=YYYY-MM-DD`(X-API-Key, 최대 90일)를 부르면
  KST 날짜별 `followup_checked`(고쳐 쓰기 검사에 들어온 꼬리질문 턴)·`tense_rewrite|keep`·`vague_ok|fail`이 나온다(원문 없음, 보관 90일).
  **11/27 행의 `followup_checked` 2는 배포 확인용 시험 대화**다(피보호자 정보가 없어 시험 데이터를 지워도 남는다).
- **A (로그로 볼 때)**: `docker logs silverbridge-ai-server` 에서 `[COMPANION-REPLY-TENSE] action=`·`[COMPANION-REPLY-VAGUE-REWRITE] ok=` 개수와 `POST /companion/dialogues/.*/reply` 수.
- **B**: `companion_turn.bot_text`(동의한 피보호자만)에서 틀 질문 꼴(`이야기 조금 더 들려주시겠어요`·`에는/에서는/와는/과는 뭐 하실 거예요`·`실 건가요`·`어떠실 것 같으세요`) 개수와 판정. 원문은 문서에 옮기지 않는다.
- **C**: `companion_session` 종료 이유별 비율과 대체 문장 비율, 켜기 전 같은 길이 기간과 비교.

## 다시 본 결과 (12/01 15:43 KST) - 여전히 데이터 없음

| 항목 | 결과 |
|---|---|
| gosky AI | 0ecb67b, 12/01 00:48 KST 기동, `.env` 스위치 키 0(코드 기본값 켬) |
| 고쳐 쓰기 횟수 표 (11/20~12/01) | 11/27 한 줄(`followup_checked` 3·`vague_ok` 1 - 시험분)뿐 |
| 쓰기 실패 | 상태 API `reviewWriteFailures` 0·`countWriteFailures` 0, 로그 0 |
| AI 턴 응답 (기동 이후) | 0 |
| BE `companion_session` (11/25 이후) | 0 |
| BE `companion_turn` (11/28 이후) | 0 |
| 검수 DB 파일 | `.db` 180KB, `-wal` 48KB, `-shm` 32KB (정상) |
| gosky 디스크 | 83% |

- 판정 보류: 실사용 말벗 대화가 아직 없다. 마지막 대화는 11/24 테스트 대화다.
- 검수 DB 백업 `data/companion_review.db.bak-20261127-wal`은 12/04 이후 지워도 된다(아직 지나지 않음).
- 다음: 실사용(또는 QA) 대화가 하루 수십 턴 이상 며칠 쌓인 뒤 같은 절차로 본다. 자료를 일부러 만들려면 테스트 피보호자 계정으로 FE에서 대화한다(`COMPANION_TEST_ALL_WARDS=true`라 아무 피보호자나 테스트 대화가 된다).
