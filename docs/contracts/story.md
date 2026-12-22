# 계약: 스토리 모드 진행도·결과 (SGL-02)

스토리 모드는 앱이 혼자 판정한다 (싱글). 결과는 서버로 보내고, **서버가 검사해서 별을 매기고 진행도(다음 스테이지 열림)를 확정한다.**

- 관련: `docs/spec.md` SGL-02, 데이터 모델 `story_progress`, `docs/screens.md` 화면 3·4·10
- 스테이지 정의(웨이브 구성, 별 기준)는 게임 설정의 `stages` (`game-config.md`)
- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본

## GET /story/stages

`Authorization` 필요. 지금 게임 설정의 스테이지와 내 진행도.

```json
{
  "configVersion": 2,
  "cleared": 2,
  "total": 5,
  "current": "1-3",
  "chapters": [
    { "chapter": 1, "stages": [
      { "code": "1-1", "order": 1, "name": "첫 출격", "waveCount": 1, "enemyCount": 3, "status": "CLEARED", "stars": 3, "bestTimeMs": 41000 },
      { "code": "1-2", "order": 2, "name": "둘러싸임", "waveCount": 2, "enemyCount": 7, "status": "CLEARED", "stars": 1, "bestTimeMs": 95000 },
      { "code": "1-3", "order": 3, "name": "쉬지 않는 적", "waveCount": 2, "enemyCount": 9, "status": "OPEN", "stars": 0, "bestTimeMs": null },
      { "code": "1-4", "order": 4, "name": "버티기", "waveCount": 3, "enemyCount": 15, "status": "LOCKED", "stars": 0, "bestTimeMs": null }
    ] }
  ]
}
```

- `status`: `CLEARED`(깸), `OPEN`(할 수 있음), `LOCKED`(앞 스테이지를 먼저 깨야 함). 첫 스테이지는 처음부터 `OPEN`
- `current`: 지금 할 차례(`OPEN`)인 첫 스테이지. 모두 깼으면 `null` (화면 3 "진행 중인 스테이지")
- `cleared` / `total`: 화면 3의 진행률 (예: 2 / 5)
- `stars`·`bestTimeMs`: 검사를 통과한 클리어 중 가장 많은 별, 가장 짧은 `playMs`. 둘은 서로 다른 판에서 왔을 수 있다
- 설정에서 빠진 스테이지의 기록은 무시한다
- 배포된 설정이 없으면 `503` `{ "code": "CONFIG_UNAVAILABLE" }`

## POST /story/results

`Authorization` 필요. 스테이지가 끝나면(클리어든 실패든) 낸다.

```json
{
  "resultId": "uuid",
  "configVersion": 2,
  "stageCode": "1-3",
  "weaponCode": "BASIC",
  "cleared": true,
  "playMs": 64000,
  "shots": 14,
  "hits": 11,
  "kills": 9,
  "hpLeft": 70,
  "maxHp": 100,
  "waveDurationsMs": [28000, 31000]
}
```

| 필드 | 설명 |
| --- | --- |
| `resultId` | **앱이 만든 UUID.** 오프라인에서 쌓았다 다시 보낼 때 중복 저장을 막는 키 |
| `configVersion` | 플레이할 때 쓴 설정 버전 (1 이상. 앱 기본값 0에는 스테이지가 없다) |
| `stageCode` | 스테이지 코드 |
| `weaponCode` | 쓴 무기 |
| `cleared` | 클리어했는지 |
| `playMs` | 플레이 시간(ms). 1 ~ 2시간. **게임 시간**이다: 일시정지한 동안은 빠진다(2026-12-22 결정) |
| `shots`, `hits`, `kills` | 쏜 수, 적에게 맞힌 수, **플레이어가 쓰러뜨린** 적 수 |
| `hpLeft`, `maxHp` | 끝났을 때 남은 HP와 최대 HP. `hpLeft ≤ maxHp`. **싱글 플레이어 최대 HP는 100** (1:1과 같다). 다르면 의심 |
| `waveDurationsMs` | **끝까지 깬** 웨이브마다 걸린 시간(ms). 클리어면 웨이브 수와 같고, 실패면 그보다 적다. `playMs`와 **같은 게임 시계**로 잰다(일시정지 제외). 서버는 벽시계 시간을 검사하지 않는다 |

### 응답

| 응답 | 언제 |
| --- | --- |
| `201 Created` 아래 본문 | 처음 낸 결과 |
| `200 OK` 같은 본문 | 같은 `resultId`를 다시 냄. 저장은 한 번만, 처음 답(`stars`, `unlocked`)을 그대로 준다 (`bestStars`는 지금 값) |
| `400` `{ "code": "BAD_REQUEST" }` | 필드 누락, 범위 밖 값, `hpLeft > maxHp` |
| `401` | 로그인 필요 |
| `409` `{ "code": "STAGE_LOCKED" }` | 아직 열리지 않은 스테이지. **저장하지 않는다**. 앞 스테이지 결과를 먼저 보낸다 |

```json
{ "resultId": "uuid", "stageCode": "1-3", "cleared": true, "accepted": true, "stars": 2, "bestStars": 3, "unlocked": ["1-4"] }
```

- `accepted`: 서버 검사를 통과했는지. `false`면 별 0, 진행도 반영 없음 (사유는 알려주지 않는다)

- `stars`: 이번 결과의 별. **서버가 계산한다** (`game-config.md` 스테이지 별 기준). 실패면 0
- `bestStars`: 이 스테이지에서 지금까지 받은 가장 많은 별
- `unlocked`: 이번 결과로 새로 열린 스테이지

## 서버 검사 (의심이면 진행도에 반영하지 않는다)

플레이한 설정(`configVersion`)의 스테이지·무기·적 스탯으로 본다.

| 규칙 | 의심으로 보는 경우 |
| --- | --- |
| 설정·스테이지·무기 | 모르는 `configVersion`, 그 설정에 없는 스테이지나 무기 |
| 웨이브 | 웨이브 하나가 3초보다 짧음, 웨이브 시간 합이 `playMs`보다 큼, 깬 웨이브 수가 맞지 않음 |
| 처치 | 스테이지 적 수보다 많음, 클리어인데 적을 다 안 잡음 |
| 맞힘 | `hits > shots`, 잡은 적을 쓰러뜨리기에 맞힌 수가 모자람 (적 hp / 무기 damage) |
| 연사 속도 | `shots`가 `playMs` 동안 무기 `rpm`으로 쏠 수 있는 수 + 1보다 많음 |
| HP | `maxHp`가 100이 아님, 클리어인데 `hpLeft`가 0 |

- 의심 결과도 저장은 하지만(사유는 서버에만) **`accepted: false`, 별 0, 진행도 반영 없음**으로 답한다. 스토리는 다른 사람과 겨루는 순위가 아니라서, 랭킹과 달리 반영 안 된 걸 앱이 알 수 있게 한다
- 같은 사람의 결과는 서버가 하나씩 처리한다
- 같은 사람의 제출은 10분에 60번까지 (`rate-limit.md`)

## 앱이 할 일

- 결과 화면(화면 10)은 앱이 바로 보여주고, 응답의 `stars`·`unlocked`로 고친다. `accepted: false`면 "기록이 반영되지 않았어요"
- 결과는 폰의 큐에 넣고 **한 번에 하나씩, 낸 순서대로** 보낸다. 응답을 받은 뒤 다음 걸 보낸다 (동시에 보내면 앞 스테이지가 처리되기 전이라 뒤 스테이지가 409가 될 수 있다)
  - `2xx`, `400`, `409`: 큐에서 빼고 다음으로. `409 STAGE_LOCKED`는 앞 결과가 의심으로 빠졌거나 설정이 바뀌어 순서가 달라진 경우다 (잠김은 **지금 설정**의 순서로 본다)
  - `429`(`Retry-After`만큼 기다림), `5xx`, 네트워크 오류, `401`(토큰 갱신 뒤): **멈추고 나중에 같은 `resultId`로** 다시 보낸다
- 큐를 다 보내면 `GET /story/stages`로 화면 상태를 다시 맞춘다
