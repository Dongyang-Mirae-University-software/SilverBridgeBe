# gosky 메모리 부족 - dev API 멈춤 대응 (2026-11-28, 전체 점검 H-2)

> 근거 점검: `(2026-11-28) audit-full-2026-11-end.md` H-2. 조치 PR: BE #529 (`d4ba35ca`).

## 1. 측정 결과 - 원인 가설 수정

점검 문서는 "직렬 GC가 스왑으로 밀려난 힙을 다시 읽느라 멈춤"으로 추정했다. 다시 재 보니 **힙 스왑이 아니다**.

| 항목 (변경 전, 11-28 11:46) | 값 |
|---|---|
| 호스트 | 31.8GB, free 962MB / available 8.8GB, **스왑 8191/8191MB 가득**, swappiness 60, 커널 5.15(MGLRU 없음), cgroup v2(`memory_recursiveprot`), Docker 29.5.1, 디스크 84% |
| 호스트 PSI | memory full 누적 45,461초(가동 56일) / io some avg300 4.0% |
| dev API 48시간 (11-26 17:13 ~ 11-28 11:42) | Hikari starvation **25회**(45.7초~**3분 3초**), `Connection is not available` 58, `Failed to validate connection` 47 |
| 스케줄러 발송 실패 ERROR | 10 (ANOMALY-REVIEW 4 · MEDICATION-REMINDER 3 · MEDICATION-MISSED 2 · ANOMALY-CLIP 1) |
| AI WS 경고 | 52 (DeploymentException 32 · SSLEngineResult 9 · code=null 4 · IOException 3) |
| dev API cgroup | anon 779M · **file 13M** · swap 3M · **refault_anon 1** · **refault_file 24,857,206** · pgmajfault 1,006,902 · 메모리 PSI full 1,466초(≈ 멈춤 합계) / io full 297초 |
| FE dev / AI / prod API | 1.95GB(anon 1.89G) / 2.4GB 제한 없음 / 0.72GB - 셋 다 refault_file 1,600만~4,400만 (같은 증상) |

- **메커니즘**: 호스트 스왑이 가득 차 익명 메모리를 내보낼 수 없으니 커널 회수가 **파일 페이지에만** 몰린다. 그래서 JVM의 libjvm·JDK 모듈(`lib/modules`)·jar 페이지가 계속 쫓겨났다가 다시 읽힌다. GC·safepoint 중에 이 페이지를 다시 읽으면 프로세스 전체가 멈춘다. 컨테이너 메모리 PSI full 합계가 멈춤 합계와 맞는다.
- **스왑 금지(memswap_limit)는 효과가 거의 없다**(익명 refault ≈ 0, 스왑 3MB). 채택하지 않았다.
- **`mem_reservation`(memory.low)로 보호하는 방법은 먹지 않는다**: 커널 5.15에서 컨테이너 scope의 유효 보호는 부모 `system.slice`의 보호를 넘지 못하는데, `system.slice`의 memory.low가 0이다. 이 값을 바꾸는 것은 호스트 systemd 설정이라 관리자 영역이다(아래 4절).
- **페이지 캐시를 휘젓는 후보**: gitlab 컨테이너 안 `tail --follow=name --retry`의 read_bytes 누적이 약 70TB(56일, 평균 약 14MB/s)다.

## 2. 바꾼 설정 (dev 전용)

`docker-compose.dev.yml` api에 다음을 넣었다. Dockerfile `JAVA_OPTS`에 더해지는 옵션이고, Dockerfile·prod는 바꾸지 않았다. gosky·vkcs `.env.dev`에 같은 변수가 없음을 확인했다.

```yaml
environment:
  JAVA_TOOL_OPTIONS: "-XX:+PerfDisableSharedMem -Xlog:gc:stdout:time"
```

- `PerfDisableSharedMem`: `/tmp/hsperfdata_*` mmap 파일 쓰기를 없앤다. 디스크 대기가 잦은 호스트에서 safepoint 멈춤을 늘리는 알려진 요인이다. 이 옵션을 켜면 jstat은 못 쓰고 jcmd는 쓸 수 있다.
- GC 로그: 다음 멈춤이 GC 안에서(긴 `Pause`) 일어나는지 밖에서 일어나는지 가르는 근거로 쓴다.
- 검토하고 뺀 옵션: `-Xms=-Xmx`·`AlwaysPreTouch`(익명 메모리를 미리 잡아 호스트 압박만 늘리고, 원인인 파일 페이지와는 무관하다) / GC 교체(SerialGC는 1.5G 컨테이너에 맞다. 멈춤은 GC 알고리즘이 아니라 페이지 회수에서 온다) / FE dev 빌드본 전환(약 1.7GB 절감이지만 배포 절차가 바뀌어 이번에는 보류 - 사용자 결정).

**적용 확인 (11-28 11:55 재생성)**: gosky·vkcs 두 서버 모두 `d4ba35ca`. `printenv JAVA_TOOL_OPTIONS` 일치, `/tmp/hsperfdata_root` 비어 있음, 기동 로그 `Picked up JAVA_TOOL_OPTIONS` 1회, `AiLiveStreamSubscriber` 연결됨, health 200, ERROR 0. vkcs CD success.

**되돌리기**: compose에서 `environment.JAVA_TOOL_OPTIONS` 두 줄을 지우고 PR을 올린 뒤 각 서버에서 `up -d api`.

## 3. 전후 비교

### 3-1. 재측정 (2026-11-30 11:25)

**구간 나누기** - 11-30 09:54~11:06에 gosky Docker 데이터 디스크(`/mnt/sdb1`)에서 I/O 오류가 나 dockerd가 멈췄다가 다시 떴다. 그때 우리 컨테이너가 모두 재시작됐다(dev API 11:08 기동). AI는 11:17에 #367로 재배포됐다.

| 구간 | 쓰임 |
|---|---|
| 변경 전 11-26 17:13 ~ 11-28 11:42 (약 42시간, 평일 목~토 새벽) | 기준 |
| **변경 후 11-28 11:56 ~ 11-30 09:54 (약 46시간, 토~월 오전)** | **비교에 쓴다** |
| 장애 11-30 09:54 ~ 11:09 | 쓰지 않는다 - 디스크 장애 영향(이 구간 dev API 발송 실패 18·풀 경고 42는 장애 탓) |
| 장애 뒤 11:09 ~ 11:25 (16분) | 너무 짧다. cgroup 카운터도 재시작으로 초기화됐다 |

| 항목 | 변경 전 | 변경 후 46시간 |
|---|---|---|
| dev API Hikari starvation | 25회 · 최대 3m3s | **1회**(11-28 13:08, 1m10s) |
| Connection is not available / validate | 58 / 47 | 0 / 2 |
| 스케줄러 발송 실패 ERROR | 10 | 0 |
| AI WS 경고 (DeploymentException) | 52 (32) | 4 (3) |
| **대조군 prod API starvation (설정 안 바꿈)** | **27회** | **2회**(11-28 13:08·11-29 20:48) |
| GC 로그 (변경 후 106줄, Full 5회) | - | 최대 Pause 164ms - 13:08 멈춤(70초)은 GC 밖에서 일어났다 |

**판정 - #529의 효과는 가려낼 수 없다.** 바꾸지 않은 prod API도 같은 비율(27 → 2)로 줄었고 멈춤 시각도 dev와 같다(11-28 13:08). 줄어든 것은 호스트 상태(주말 부하 등) 덕분으로 본다.
- GC 로그로 확인된 것: 멈춤은 GC가 아니라 페이지 회수 쪽에서 온다. GC 종류·힙 옵션은 바꿀 필요가 없다.
- 장애 뒤 호스트 스왑은 6543/8191MB로 가득 차 있지 않다(dockerd 재시작으로 컨테이너가 다시 뜨며 일부 비워짐). 다시 차면 멈춤도 돌아올 수 있다.
- **다시 잴 때**: 12-03(수) 12시 이후, 12-01 00:00~12-03 00:00 평일 48시간. dev·prod 두 컨테이너의 starvation과 그때의 스왑 사용량을 함께 본다. prod와 차이가 나지 않으면 #529는 효과 없음으로 확정하고 옵션은 진단용(GC 로그)으로만 유지한다.

측정 명령: `docker logs --since <시각> dmu-dev-api`(·`dmu-prod-api`, 읽기만)에서 위 문자열을 타임스탬프 구간별로 센다. cgroup `memory.pressure`·`memory.stat`.

### 3-2. 평일 재측정 (2026-12-03 10:00 KST) - 판별 불가

**측정을 제약한 것**
- dev API 컨테이너가 12-02 13:16에 다시 만들어져(BE #536 배포) **그 전 dev 로그가 남아 있지 않다.** dev와 prod를 같은 구간에서 견줄 수 있는 평일은 12-02 13:17 ~ 12-03 00:00(10시간 43분)뿐이다.
- 호스트가 12-02 11:15에 재부팅됐다(`last -x`, 원인은 확인하지 못함). cgroup·PSI 카운터와 prod API 프로세스가 그때 새로 시작했다.
- 커널 I/O 오류는 11-30 11:06:14(장애 구간 끝)가 마지막이고 그 뒤로는 없다.

| 구간 (KST) | 컨테이너 | starvation | Connection n/a / validate | ERROR | AI WS DeploymentException / SSL |
|---|---|---|---|---|---|
| 11-30 11:09 ~ 12-02 11:15 (48시간, 월~수) | prod | **1** (12-01 15:17, 3분 5초) | 0 / 1 | 0 | 41 / 11 |
| 같은 구간 | dev | 로그 없음 | - | - | - |
| **12-02 13:17 ~ 12-03 00:00 (공통 구간)** | **prod** | **0** | 0 / 0 | 0 | 6 / 2 |
| **같은 구간** | **dev** | **0** | 0 / 0 | 0 | 6 / 2 |
| 12-03 00:00 ~ 10:02 (목, 참고) | prod / dev | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 |

AI WS 경고 수에는 이 기간 AI 재배포에 따른 끊김이 섞여 있을 수 있다.

| 12-03 10:00 값 | dev API | prod API |
|---|---|---|
| 카운터 기간 | 컨테이너 생성 뒤 약 21시간 | 재부팅 뒤 약 23시간 |
| anon / file | 532MB / 17MB | 436MB / 25MB |
| 컨테이너 스왑 | 144MB | 195MB |
| refault_file / refault_anon | 1,931,072 / 36,272 | 1,626,539 / 90,531 |
| pgmajfault | 100,467 | 118,975 |
| 메모리 PSI full 누적 | 24.4초 | 23.3초 |
| io PSI full 누적 | 16.2초 | 15.9초 |

- 호스트: 스왑 **8190/8191MB(다시 가득)**, available 15.7GB, swappiness 60, 메모리 PSI avg300 0.07%, 디스크 `/` 83%.
- dev GC 로그: 12-02 13:54에 Full 1건 1,114ms(`CodeCache GC Threshold`)가 있었고 나머지는 500ms 미만(12-03은 최대 39ms). Hikari 경고로 이어지지 않았다.
- 11-30 15:25와 12-01 01:38에 `ollama`의 `llama-server`(익명 메모리 약 13.2GiB·11.5GiB)가 호스트 전역 OOM으로 종료됐다.

**판정 - #529 효과는 판별 불가.**
- 공통 구간에서 dev·prod 모두 0회다. 대조군 prod 자체가 평일 48시간에 1회(11-26~28에는 27회)라, 차이를 가를 만큼 멈춤이 일어나지 않았다.
- 3-1에서 정한 "prod와 차이가 없으면 효과 없음 확정"은 적용하지 않는다. 비교할 dev 로그가 대부분 없고 공통 구간이 10시간 남짓이다.
- 스왑이 다시 가득 찼는데도 재부팅 뒤에는 멈춤이 없었다. 스왑이 가득 찬 것만으로는 멈추지 않는 것으로 보이나, 재부팅 뒤 하루가 안 된 관찰이라 확정하지 않는다.
- 옵션은 그대로 둔다(GC 로그는 진단용). 날짜를 정한 재측정은 더 잡지 않고, **멈춤이 다시 보일 때** 같은 명령으로 dev·prod를 함께 잰다. 배포하면 dev 로그가 사라지므로 그때는 재배포 전에 먼저 센다.

## 4. 서버 관리자 요청문 (초안 - 보내지 않음)

> (12-03 갱신) gosky 공용 서버의 메모리 상태 때문에 저희 컨테이너(dmu-dev-api·dmu-prod-api)가 11-26~28 약 42시간에 각 25·27회, 한 번에 최대 3분가량 멈췄습니다. 이후에는 크게 줄어 11-30~12-02 평일 48시간에 prod 1회(12-01 15:17, 3분), 12-02 재부팅 뒤 12-03 10시까지는 0회입니다. 다시 생기지 않도록 아래를 확인 부탁드립니다.
> 1. **스왑 8GB가 12-02 재부팅 하루 만에 다시 가득 찼습니다**(12-03 10:00, 8190/8191MB, available 약 15.7GB). 스왑을 많이 쓰는 쪽은 gitlab bundle(약 1.9GB)·uvicorn(약 1.8GB, 이 중 약 1.4GB는 저희 AI 서버)·mysqld(약 1.0GB)·java(약 0.8GB, 저희 API 포함)·sqlservr(약 0.6GB)입니다. 스왑을 늘리는 것을 검토해 주실 수 있을까요?
> 2. **gitlab 컨테이너가 약 9.3GB**(12-03, 11-28 6.3GB·11-30 7.2GB)로 가장 큽니다. puma·sidekiq 워커 수를 줄이거나 메모리 제한을 거는 것을 검토해 주실 수 있을까요?
> 3. gitlab 컨테이너 안의 로그 `tail --follow=name --retry` 프로세스가 재부팅 뒤 약 23시간에 디스크에서 약 655GB(평균 약 8MB/s)를 읽었습니다(11-28 이전 56일간은 약 70TB). 페이지 캐시를 밀어내는 원인으로 보입니다.
> 4. `ollama`의 `llama-server`(약 11~13GiB)가 11-30 15:25, 12-01 01:38에 호스트 메모리 부족(전역 OOM)으로 종료됐습니다. 사용하시는 분이 있다면 동시에 올리는 모델 크기를 확인해 주세요.
> 5. (선택) `systemctl set-property system.slice MemoryLow=...`처럼 컨테이너가 속한 slice에 보호값을 주면, 컨테이너별 `mem_reservation`이 실제로 먹게 됩니다(11-28 확인 당시 0이라 무효).

## 5. 남은 위험

- AI 서버(`silverbridge-ai-server`)도 같은 증상이다(제한 없음, refault_file 2,400만). AI WS가 끊기는 원인이 AI 쪽 멈춤일 수도 있다 - 재시작이 필요해 이번 범위 밖이다.
- 긴급 알림(SOS·이상감지)은 1회만 시도한다 / 어르신 SOS 화면은 10초 뒤 "전송 실패"를 보인다 / BE 끊김 감지 180초 > AI 약 40초 - 점검 제안으로 따로 다룬다.
