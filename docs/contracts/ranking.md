# 계약: 랭킹 기록 제출·검증·조회 (SGL-04)

싱글 랭킹 모드(무한 웨이브)가 끝나면 앱이 기록을 서버에 낸다. 앱이 판정한 기록이라 서버는 그대로 믿지 않고, **말이 되는지 검사해서 VALID / SUSPECT로 저장**한다. 랭킹에는 VALID만 나온다.

- 관련: `docs/spec.md` SGL-03(랭킹 모드), SGL-04(랭킹·기록 검증), "랭킹 기록 검증", 데이터 모델 `ranking_runs`
- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본

## POST /ranking/runs

`Authorization: Bearer <access token>` 필요 (`docs/contracts/auth.md`).

```json
{
  "runId": "7d2f...-uuid",
  "configVersion": 1,
  "weaponCode": "BASIC",
  "bestWave": 14,
  "score": 18200,
  "playMs": 412000,
  "shots": 380,
  "kills": 212,
  "waveDurationsMs": [21000, 24500, 26100, "... 웨이브마다 1개, bestWave개"]
}
```

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `runId` | string (UUID) | **앱이 만든다.** 오프라인에서 쌓았다가 다시 보낼 때 중복 저장을 막는 키 |
| `configVersion` | int | 플레이할 때 쓴 게임 설정 버전 (`game-config.md`). 앱 기본값(0)으로 했으면 0 |
| `weaponCode` | string | 사용한 무기. 영문 대문자·숫자·`_` 1~32자 |
| `bestWave` | int | 끝까지 깬 웨이브 수 (0 ~ 10,000) |
| `score` | int | 점수 (0 이상, 정수). **아직 서버가 검증할 수 없어서 랭킹 순서에는 쓰지 않는다** (점수 규칙이 정해지면 검사 추가) |
| `playMs` | long | 전체 플레이 시간(ms). 1 ~ 6시간 |
| `shots` | int | 쏜 횟수 (0 ~ 1,000,000) |
| `kills` | int | 처치 수 (0 ~ 1,000,000) |
| `waveDurationsMs` | long[] | 깬 웨이브마다 걸린 시간(ms, 각각 0 ~ 6시간). 길이는 `bestWave`와 같다 |

### 응답

| 응답 | 언제 |
| --- | --- |
| `201 Created` `{ "runId", "bestWave", "score" }` | 처음 낸 기록 |
| `200 OK` 같은 본문 | 같은 `runId`를 다시 냄 (오프라인 재전송). 저장은 한 번만, 처음 결과를 그대로 돌려준다 |
| `400` `{ "code": "BAD_REQUEST" }` | 필드 누락, 범위 밖 값, 정수 자리에 소수, `waveDurationsMs` 길이가 `bestWave`와 다름 등 모양이 틀림 |
| `401` `{ "code": "UNAUTHORIZED" }` | 로그인 필요 |

- 서버는 기록을 `VALID` 또는 `SUSPECT`로 저장하지만 **응답에는 어느 쪽인지 넣지 않는다.** SUSPECT여도 201이다. 알려주면 `runId`만 바꿔가며 검사 기준선을 찾아낼 수 있기 때문이다
- 앱은 결과 화면을 똑같이 보여준다. SUSPECT 기록은 랭킹에만 안 나온다
- 의심 사유는 서버에만 저장한다

## 서버 검사 규칙 (SUSPECT가 되는 경우)

플레이에 쓴 설정(`configVersion`)의 무기·적 스탯으로 계산한다.

| 규칙 | 의심으로 보는 경우 |
| --- | --- |
| 알 수 없는 설정 | `configVersion`이 0(앱 기본값)도, 배포된 올바른 버전도 아님 |
| 알 수 없는 무기 | 그 설정에 `weaponCode`가 없음 |
| 연사 속도 | `shots`가 `playMs` 동안 무기 `rpm`으로 쏠 수 있는 수 + 1보다 많음 |
| 처치 수 | 처치마다 최소 `ceil(가장 약한 적 hp / 무기 damage)`발이 필요한데, `kills × 그 수 > shots` |
| 웨이브 시간 | 웨이브 하나가 3초보다 짧음 |
| 시간 합계 | 웨이브 시간의 합이 `playMs`보다 큼 |
| 웨이브와 처치 | `kills < bestWave` (웨이브를 깨려면 적을 최소 하나는 쓰러뜨려야 한다. 웨이브 구성이 정해지면 실제 적 수로 바꾼다) |

- 버전 0(앱 기본값)은 서버 첫 설정(v1)과 같은 값으로 검사한다. **앱 기본값(`src/config/*.default.json`)은 v1과 같게 유지하고**, 바꿔야 하면 서버의 이 대응도 같이 바꾼다
- 같은 사람의 반복 제출은 10분에 30번까지 (`rate-limit.md`)
- 나중에 할 것: 점수 검사, `configVersion`을 앱이 고르므로 가장 느슨한 옛 버전을 고르는 경우 막기(예: 최근 배포 버전만 인정)

## GET /ranking?period=all|weekly

`Authorization: Bearer <access token>` 필요. `period`를 빼거나 비우면 `all`. 대소문자는 가리지 않는다.

```json
{
  "period": "WEEKLY",
  "periodStart": "2027-03-07T15:00:00Z",
  "periodEnd": "2027-03-14T15:00:00Z",
  "entries": [
    { "rank": 1, "nickname": "게스트48291307", "weaponCode": "BASIC", "bestWave": 21, "isMe": false },
    { "rank": 2, "nickname": "게스트10829494", "weaponCode": "BASIC", "bestWave": 14, "isMe": true }
  ]
}
```

- **상위 50명.** 사용자마다 기간 안의 VALID 기록 중 최고 기록 하나만 나온다
- 순서: `bestWave` 높은 순 → 그 기록을 먼저 낸 순. 순위는 겹치지 않는다(1, 2, 3 …)
  - 점수는 서버가 검증할 수 없어서 순서에 쓰지 않고 내려주지도 않는다
  - 같은 사람이 같은 웨이브를 여러 번 냈으면 처음 낸 기록(그때 무기)이 대표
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
  "bestWave": 14,
  "weaponCode": "BASIC"
}
```

- `rank`, `bestWave`, `weaponCode`: 그 기간에 VALID 기록이 없으면 `null` (SUSPECT 기록만 있어도 `null`)
- `totalPlayers`: 그 기간에 VALID 기록이 있는 사람 수
- 순위 계산은 `GET /ranking`과 같다. 50위 밖이어도 순위가 나온다
- 응답 코드는 `GET /ranking`과 같다

### 조회 메모

- 탈퇴한 계정은 랭킹 목록에서 빠진다. 탈퇴 기능을 만들 때 그 계정 기록을 순위 계산에서도 빼는 처리를 같이 넣는다
- 주간 랭킹 Redis 캐시(`spec.md`의 `ranking:weekly`)는 조회가 느려지면 붙인다. 지금은 PostgreSQL에서 바로 계산한다
