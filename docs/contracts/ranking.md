# 계약: 랭킹 기록 제출·검증·조회 (SGL-03, SGL-04)

싱글 랭킹 모드는 **60초 타임어택**이다 (2026-12-22 결정, 무한 웨이브에서 바뀜). 60초 동안 적이 계속 나오고, 잡은 적의 점수와 연속 처치 콤보로 점수를 매긴다. 끝나면 앱이 기록을 서버에 낸다. 앱이 판정한 기록이라 서버는 그대로 믿지 않고, **처치 목록으로 점수를 다시 계산하고 말이 되는지 검사해서 VALID / SUSPECT로 저장**한다. 랭킹에는 VALID만 나온다.

- 관련: `docs/spec.md` SGL-03(랭킹 모드), SGL-04(랭킹·기록 검증), "랭킹 기록 검증", 데이터 모델 `ranking_runs`
- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본

## 게임 규칙 (앱과 서버가 같은 계산을 한다)

| 규칙 | 값 |
| --- | --- |
| 제한 시간 | 60초 (`60,000ms`). 시간이 다 돼야 기록을 낸다. 중간에 그만두면 기록을 내지 않는다 |
| 맞았을 때 | 1초 경직(못 쏨). 게임 오버 없음. 서버는 검사하지 않는다 |
| 처치 점수 | 적 종류별 `points` (`game-config.md`의 `enemies[].points`, 없으면 100) |
| 콤보 | 직전 처치 뒤 **3초(3,000ms) 이내**에 또 잡으면 콤보 +1 (정확히 3초도 이어짐). 첫 처치와 끊긴 뒤 처치는 콤보 1 |
| 콤보 보너스 | 콤보 하나마다 +10%, 최대 +100% (콤보 11부터 2배) |
| 처치 한 번 점수 | `floor(points × (100 + 10 × min(콤보 − 1, 10)) / 100)` (정수 계산) |
| 기록 점수 | 처치 한 번 점수의 합 |

## POST /ranking/runs

`Authorization: Bearer <access token>` 필요 (`docs/contracts/auth.md`).

```json
{
  "runId": "7d2f...-uuid",
  "configVersion": 2,
  "weaponCode": "BASIC",
  "score": 2310,
  "shots": 64,
  "hits": 25,
  "kills": [
    { "atMs": 4120, "enemyCode": "DUMMY" },
    { "atMs": 6030, "enemyCode": "DUMMY" },
    "... 처치마다 1개, 시각 순서"
  ]
}
```

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `runId` | string (UUID) | **앱이 만든다.** 오프라인에서 쌓았다가 다시 보낼 때 중복 저장을 막는 키 |
| `configVersion` | int | 플레이할 때 쓴 게임 설정 버전 (`game-config.md`). 앱 기본값(0)으로 했으면 0 |
| `weaponCode` | string | 사용한 무기. 영문 대문자·숫자·`_` 1~32자 |
| `score` | int | 앱이 계산한 점수 (0 ~ 100,000,000). 서버가 `kills`로 다시 계산해서 다르면 의심 |
| `shots` | int | 쏜 횟수 (0 ~ 100,000) |
| `hits` | int | 적에게 맞힌 횟수 (0 ~ 100,000) |
| `kills` | object[] | 처치 목록 (최대 10,000개). `atMs`: 시작(카운트다운 끝)부터 처치까지 ms, 0 ~ 60,000 정수. `enemyCode`: 쓰러뜨린 적 코드(영문 대문자·숫자·`_` 1~32자). **`atMs` 순서**(같은 값도 모양으로는 받지만, 처치 사이가 발사 간격보다 짧으면 의심) |

### 응답

| 응답 | 언제 |
| --- | --- |
| `201 Created` `{ "runId", "score", "kills" }` | 처음 낸 기록. `score`는 낸 값 그대로, `kills`는 처치 수 |
| `200 OK` 같은 본문 | 같은 `runId`를 다시 냄 (오프라인 재전송). 저장은 한 번만, 처음 결과를 그대로 돌려준다 |
| `400` `{ "code": "BAD_REQUEST" }` | 필드 누락, 범위 밖 값, 정수 자리에 소수, `kills`가 시각 순서가 아님 등 모양이 틀림 |
| `401` `{ "code": "UNAUTHORIZED" }` | 로그인 필요 |

- 서버는 기록을 `VALID` 또는 `SUSPECT`로 저장하지만 **응답에는 어느 쪽인지 넣지 않는다.** SUSPECT여도 201이다. 알려주면 `runId`만 바꿔가며 검사 기준선을 찾아낼 수 있기 때문이다
- 앱은 결과 화면을 똑같이 보여준다. SUSPECT 기록은 랭킹에만 안 나온다
- 의심 사유는 서버에만 저장한다

## 서버 검사 규칙 (SUSPECT가 되는 경우)

플레이에 쓴 설정(`configVersion`)의 무기·적 스탯으로 계산한다.

| 규칙 | 의심으로 보는 경우 |
| --- | --- |
| 알 수 없는 설정 | `configVersion`이 0(앱 기본값)도, 배포된 올바른 버전도 아님 |
| 시즌 전 설정 | 그 설정 버전이 **랭킹 시즌 시작 버전(지금 3)보다 낮음**. 앱 기본값(0)은 v1로 보므로 여기에 걸린다 |
| 랭킹에 없는 적 | 그 설정에서 `rankingWeight`가 0인 적(예: 보스)을 잡았다는 처치가 있음 |
| 알 수 없는 무기 | 그 설정에 `weaponCode`가 없음 |
| 알 수 없는 적 | `kills`의 `enemyCode`가 그 설정의 `enemies`에 없음 |
| 명중 | `hits > shots` |
| 연사 속도 | `shots`가 60초 동안 무기 `rpm`으로 쏠 수 있는 수 + 1보다 많음 |
| 처치에 필요한 명중 | 처치마다 `ceil(그 적 hp / 무기 damage)`발이 필요한데, 그 합이 `hits`보다 큼 |
| 처치 속도 | 처치 목록을 앞에서부터 더한 필요 명중 수가, 그 처치 시각(`atMs`)까지 무기 `rpm`으로 쏠 수 있는 수 + 1보다 큰 처치가 있음 |
| 처치 간격 | 이어진 두 처치 사이가 `60000 / rpm − 1`ms보다 짧음 (처치는 마지막 한 발로 일어나고 한 발로 둘을 쓰러뜨릴 수 없다. 1ms는 반올림 여유) |
| 점수 | 위 "게임 규칙"으로 다시 계산한 점수가 `score`와 다름 |

- 장전 시간은 빼고 계산한다(느슨한 쪽). 장전까지 넣으면 정상 기록이 걸릴 수 있어서다
- 버전 0(앱 기본값)은 서버 첫 설정(v1)과 같은 값으로 검사한다. **앱 기본값(`src/config/*.default.json`)은 v1과 같게 유지하고**, 바꿔야 하면 서버의 이 대응도 같이 바꾼다
- 같은 사람의 반복 제출은 10분에 30번까지 (`rate-limit.md`)
- **점수 비교 가능성과 시즌**: 랭킹은 점수로 줄 세우므로, 적 `points`·`hp`나 무기 `rpm`·`damage`를 바꾸는 설정 배포는 옛 기록과 점수 기준이 달라진다. 그런 배포를 할 때는 **랭킹 시즌 시작 버전을 그 버전으로 올린다**(서버 `TimeAttack.SEASON_MIN_CONFIG_VERSION`). 시즌 1은 v3부터(2026-12-22)
  - 앱이 서버에 못 닿아 내장 기본값(0)으로 한 판은 랭킹에 오르지 않는다. 앱은 서버 설정을 받은 뒤에 랭킹 판을 시작하는 게 맞다
- 나중에 할 것: 같은 시즌 안에서 옛 버전을 고르는 경우 막기(시즌 안 버전끼리 점수 기준이 같으면 문제없음), 적이 나오는 속도 검사

## GET /ranking?period=all|weekly

`Authorization: Bearer <access token>` 필요. `period`를 빼거나 비우면 `all`. 대소문자는 가리지 않는다.

```json
{
  "period": "WEEKLY",
  "periodStart": "2027-03-07T15:00:00Z",
  "periodEnd": "2027-03-14T15:00:00Z",
  "entries": [
    { "rank": 1, "nickname": "게스트48291307", "weaponCode": "BASIC", "score": 4820, "isMe": false },
    { "rank": 2, "nickname": "게스트10829494", "weaponCode": "BASIC", "score": 2310, "isMe": true }
  ]
}
```

- **상위 50명.** 사용자마다 기간 안의 VALID 기록 중 최고 기록 하나만 나온다
- 순서: `score` 높은 순 → 그 기록을 먼저 낸 순. 순위는 겹치지 않는다(1, 2, 3 …)
  - 같은 사람이 같은 점수를 여러 번 냈으면 처음 낸 기록(그때 무기)이 대표
- `weekly`: **한국 시간 월요일 00:00부터 다음 월요일 00:00 전까지** 낸 기록. `periodStart`, `periodEnd`는 UTC. `all`이면 둘 다 `null`
- `isMe`: 요청한 사람 본인 줄이면 `true`
- 국가는 계정에 국가 정보가 생기면 추가한다

| 응답 | 언제 |
| --- | --- |
| `200 OK` | 정상. 기록이 없으면 `entries`가 빈 배열 |
| `400` `{ "code": "BAD_REQUEST" }` | `period`가 `all`, `weekly`가 아님 |
| `401` `{ "code": "UNAUTHORIZED" }` | 로그인 필요 |

## GET /ranking/me?period=all|weekly

```json
{
  "period": "ALL",
  "periodStart": null,
  "periodEnd": null,
  "totalPlayers": 128,
  "rank": 37,
  "score": 2310,
  "weaponCode": "BASIC"
}
```

- `rank`, `score`, `weaponCode`: 그 기간에 VALID 기록이 없으면 `null` (SUSPECT 기록만 있어도 `null`)
- `totalPlayers`: 그 기간에 VALID 기록이 있는 사람 수
- 순위 계산은 `GET /ranking`과 같다. 50위 밖이어도 순위가 나온다
- 응답 코드는 `GET /ranking`과 같다

### 조회 메모

- 탈퇴한 계정은 랭킹 목록에서 빠진다. 탈퇴 기능을 만들 때 그 계정 기록을 순위 계산에서도 빼는 처리를 같이 넣는다
- 주간 랭킹 Redis 캐시(`spec.md`의 `ranking:weekly`)는 조회가 느려지면 붙인다. 지금은 PostgreSQL에서 바로 계산한다
