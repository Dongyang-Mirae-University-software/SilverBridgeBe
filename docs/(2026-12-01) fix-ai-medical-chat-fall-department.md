# (2026-12-01) AI 의료 챗 - 낙상·마비 집 관리 문장(M-4)·우울+신체 증상 진료과(M-5)·말벗 기본값 문서 정정

- 근거: `(2026-11-28) audit-full-2026-11-end.md` 🟡 M-4·M-5, "문서 낡음" AI 2행
- AI PR #371 → 머지 `3800c71` (커밋 `37b2e31` M-4 · `2358296` M-5 · `42000de` 문서)
- gosky 반영: 2026-12-01 15:59:44 KST 재기동, 롤백 태그 `sb-ai-rollback:20261201-medical-fall-dept` 1개
- 버그 수정이다. 모델·프롬프트 실험이 아니고 성능 측정은 하지 않았다(유료 API 키·실제 챗 전송 없음).

## 1. 전제 검증 (점검 문서와 실제)

| 전제 | 실제 |
|---|---|
| M-4 제외어가 화상·가슴·머리·배뿐 | 사실(`joint_home_care`) |
| M-4 "넘어졌는데 허리가 아파 못 일어나요"에 냉찜질 문장(추정) | **그 문장은 아님** - 응급 판정(`못일어나`)이라 응급 답 경로에서 고정 줄을 붙이지 않는다. "한쪽 팔다리에 힘이 없어요"도 응급, "갑자기 마비가 왔어요"는 관절 낱말이 없어 안 붙음. **비응급 낙상·마비·힘 빠짐·저림 + 관절 통증 + "어떻게"**("넘어졌는데 허리가 아파요 집에서 어떻게 해요?", "마비가 오고 무릎이 아파요 어떻게 해요?")에는 실제로 붙었다. 찜질 질문은 `hot_cold_pack` |
| M-5 우울 질문이면 진료과를 정신건강의학과로 덮음 | 사실 - 질문 꼴(어떻게·병원·?)이 있을 때. 덮은 과로 `align_department`가 모델의 내과·정형외과를 정신건강의학과로 바꿨다 |
| 위기 경로는 별개 | 사실 - 자해 신호면 `is_depression_question` False, 위기 고정 답 먼저 |
| 문서 낡음 | 모두 사실 + `.env.example` HISTORY 주석("기본 off", 실제 summary)도 낡음 |

## 2. 변경 파일

| 파일 | 내용 |
|---|---|
| `app/services/chat_keywords.py` | `HOME_CARE_FALL`(넘어지·낙상·미끄러지 계열), `HOME_CARE_WEAKNESS`(마비·힘이없/빠/안들·힘을못·못일어나·못움직·저리 계열), `BODY_COMPLAINT`(아프·통증·쑤시·저리·숨차·가슴답답·설사·구토·소화안·속쓰리·열나·어지러·붓) - 목록 한 곳 |
| `app/services/medical_llm_service.py` | `joint_home_care`: 낙상·약함 제외. `hot_cold_pack`: 약함만 제외(A안 - 넘어진 뒤 "찜질 해도 돼요?" 직접 질문 답은 유지). `answer_department`: 우울 + 신체 증상 호소면 신체 증상 과, 과가 없으면 None(모델 과를 덮지 않음), 호소어 없으면 정신건강의학과. 정신건강의학과는 기존 `depression_help_line`이 안내(새 문장 없음) |
| `tests/test_medical_fall_department.py` | 새 테스트 29 |
| `reply_service.py:187` 주석, `test_companion_reply_trim_last.py` docstring, `.env.example` | STRICT 기본 끔·TRIM 기본 켬·HISTORY 기본 summary 정정, `COMPANION_REPLY_TENSE_FIX=rewrite`·`VAGUE_REWRITE=true`·`VAGUE_REDO=false` 추가(기본값만) |

"다리가 저려요"처럼 가벼운 저림도 집 관리 줄이 빠지지만, 저림에는 `numbness_stroke_sign`(한쪽이면 119)이 그대로 붙어 안내가 비지 않고 "쉬고 냉찜질"과 어긋나지 않는다.

## 3. 바뀌지 않는 것
응급 판정·119 안내(H-1 경로: `emergency_signals`·`fallback_emergency_signals`), 자해 위기 고정 답, 라우터 프롬프트, 의료 프롬프트 문구, 모델 설정, BE 응답 필드.

## 4. 재생 결과
- 시험지 판정 재생(라우터 0회, 옛 `main 23f1c1e` ↔ 새, gosky 운영 이미지 `--network none`): `tests/eval` 18파일 사용자 턴 1,420(고유 658). `classify_intent`·`emergency_signals`·`fallback_emergency_signals`·고정 줄·`answer_department`·빈 칸 틀·과 맞추기 **차이 0** - 시험지에 낙상+집 관리, 우울+신체 증상 문장이 없다.
- 점검 예문 29개 옛/새: 바뀐 턴 24, 응급 판정 차이 0. 집 관리 줄 제거(낙상·마비·힘 빠짐·저림 + 관절), 저림 찜질 질문의 `hot_cold_pack` 제거, 진료과 정신건강의학과 → 내과·신경과·정형외과(우울 + 신체 증상), 가슴 답답·숨참은 None. 모두 의도한 변화.

## 5. 테스트
- 새 테스트 + 관련 2파일: 99 passed
- 변이 5종(넘어졌·마비·저림 빼기, M-5 분기 되돌리기, joint 약함 제외 빼기): 모두 실패로 잡힘
- 전체 pytest(gosky 운영 이미지, `docker run --rm --network none`, 작업 트리 사본, API 키 빈 값, pytest 임시 주입): **5834 passed · 12 skipped · 1 failed**(228초) - 실패는 `test_clip_encoder` `pgrep` 없음(기존 환경). 끝난 뒤 이번 컨테이너 잔여 0.
- 저장소에 CI 없음.

## 6. 배포 기록 (gosky)
- 전: `0ecb67b`(#369), 측정 잠금 없음, 디스크 83%. dmesg I/O 오류 264건은 모두 11-30 11:05~11:07(이미 복구된 장애) - 새 오류 없음.
- 롤백 태그 `sb-ai-rollback:20261201-medical-fall-dept`(`8cbbd7997d52`) → `git pull --ff-only origin main && docker compose up -d --build ai-server` → `3800c71`
- 확인: `127.0.0.1:6017/health` 200, `Application startup complete`, `MEDGEMMA-LOAD quant=int8`, Traceback·ERROR·5xx 0, BE `dmu-dev-api` `AiLiveStreamSubscriber` 502 몇 번 뒤 16:00:08 재연결. 챗봇에 메시지는 보내지 않았다.
- 이전 롤백 태그 `20261201-overdose-boundary` 삭제(롤백 태그 1개 유지). dangling 이미지 0이라 prune 없음. 디스크 전후 83% → 83%.

## 7. 후속 (범위 밖, 이번에 손대지 않음)
- "손목·발목"이 "목"으로 걸려 `cough_red_flag`·이비인후과가 붙는다(`symptom_department`·기침 규칙). → **조치(12-01 AI #372, `(2026-12-01) fix-ai-medical-chat-stroke-palsy.md`)**
- "갑자기 마비가 왔어요"·"마비가 오고 무릎이 아파요"가 응급 신호로 잡히지 않는다 - 응급 판정 변경이라 기능 점검(B)과 함께. → **조치(12-01 AI #372, 같은 문서. 기능 점검(B)은 아직)**
