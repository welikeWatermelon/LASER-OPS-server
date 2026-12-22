# 계약: 게임 설정 (무기·적·스테이지 스탯)

서버가 무기·적·스테이지 스탯을 내려주고, 앱은 받아서 폰에 저장했다가 쓴다. 오프라인이면 마지막으로 받은 저장본으로 싱글을 한다.

- 관련: `docs/spec.md` CFG-01(게임 설정 배포), CFG-02(오프라인 캐시), 데이터 모델 `game_configs`
- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본
- 필드를 바꾸면 서버(`com.laserops.config`)와 앱(`src/config/`, 기본값 JSON)을 같이 맞춘다

## API

```
GET /config/game
If-None-Match: "3"        (선택. 폰에 저장된 설정의 ETag)
```

| 응답 | 언제 | 본문 |
| --- | --- | --- |
| `200 OK` + `ETag: "<version>"` | 새 설정이 있거나 If-None-Match가 없을 때 | 아래 GameConfig |
| `304 Not Modified` | If-None-Match가 지금 버전과 같을 때 | 없음. 앱은 저장본을 그대로 쓴다 |
| `503 Service Unavailable` | 배포된 설정이 하나도 없을 때 | `{ "code": "CONFIG_UNAVAILABLE", "message": ... }` |

- **앱은 받은 `ETag` 헤더 값을 따옴표까지 그대로 저장했다가 `If-None-Match`로 보낸다.** `3`처럼 따옴표 없이 보내면 항상 200이 온다
- `Cache-Control: no-cache` — 앱은 매번 서버에 물어보되, 바뀌지 않았으면 304로 가볍게 끝난다
- 로그인 없이 부른다 (게스트 발급 전에도 설정은 필요하다)

## GameConfig

```json
{
  "version": 1,
  "publishedAt": "2026-12-21T00:00:00Z",
  "weapons": [
    { "code": "P17", "name": "P17 권총", "damage": 100, "rpm": 300, "magazineSize": 17, "reloadMs": 1500 }
  ],
  "enemies": [
    { "code": "DUMMY", "name": "정찰 드론", "hp": 100, "radiusM": 0.3, "points": 100,
      "role": "DRONE", "speedMps": 0.22, "stopDistanceM": 2.0, "attackEveryMs": 3000, "attackDamage": 10, "attackWarnMs": 700, "rankingWeight": 5 }
  ],
  "stages": []
}
```

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `version` | int | 설정 버전. 올라가기만 한다. ETag와 같은 값 |
| `publishedAt` | string (ISO-8601) | 배포 시각. 소수점 초가 붙을 수 있다 |
| `weapons[].code` | string | 무기 코드. ShotInput의 `weaponCode`와 같은 값 |
| `weapons[].name` | string | 화면 표시용 이름 |
| `weapons[].damage` | int | 한 발 데미지 |
| `weapons[].rpm` | int | 분당 발사 수. 앱과 서버 모두 이보다 빠른 발사는 무시한다 |
| `weapons[].magazineSize` | int | 탄창 |
| `weapons[].reloadMs` | int | 재장전 시간(ms) |
| `enemies[].code` | string | 적 행동 코드 (모델·디자인은 별도). 영문 대문자·숫자·`_` 1~32자 (랭킹 처치 목록이 이 모양만 받는다) |
| `enemies[].name` | string | 표시용 이름 |
| `enemies[].hp` | int | 체력 |
| `enemies[].radiusM` | number | 명중 판정 반지름(m). `game-events.md`의 각도 판정에 쓴다 |
| `enemies[].points` | int | 랭킹 타임어택에서 처치 한 번의 기본 점수 (1 ~ 100,000). **없으면 100** (v1·v2 설정에는 없다). 콤보 계산은 `ranking.md` |
| `enemies[].role` | string | 적 종류 (SGL-01): `DRONE`(기본), `RANGED`(멀리서 멈춰 쏨), `CHARGER`(빠르게 돌격), `TANK`(느리고 단단함), `BOSS`(보스). 앱이 모양과 연출을 고른다. 없으면 `DRONE` |
| `enemies[].speedMps` | number | 다가오는 속도(m/s), 0 초과 5 이하. 없으면 0.22 |
| `enemies[].stopDistanceM` | number | 이 거리까지 다가와 멈추고 공격(m), 0.5 ~ 5. 없으면 2.0. 적은 플레이어 주변 4.2~5m에서 나온다 |
| `enemies[].attackEveryMs` | int | 멈춘 뒤 공격 간격(ms), 500 ~ 60,000. 없으면 3,000 |
| `enemies[].attackDamage` | int | 공격 한 번의 피해(스토리 HP 100 기준), 0 ~ 100. 없으면 10. 랭킹에서는 피해 대신 1초 경직 |
| `enemies[].attackWarnMs` | int | 공격 직전 경고 표시 시간(ms), 0 ~ `attackEveryMs`. 없으면 700 |
| `enemies[].rankingWeight` | int | 랭킹 타임어택에 나오는 비율, 0 ~ 100 (0이면 안 나옴). 없으면 1. 하나 이상은 1 이상이어야 한다 |
| `stages` | array | 스토리 스테이지 정의 (아래 "스테이지"). v1은 빈 배열, v2부터 임시 챕터 1, v3부터 적 4종 섞인 챕터 1 |

- 적 행동 값(`role` ~ `rankingWeight`)은 앱이 적을 움직이는 데 쓰고, 서버는 값 범위만 검사한다. 서버의 결과 검사는 `hp`·`points`와 무기 값만 쓴다
- **랭킹 점수 기준이 바뀌는 배포**(`points`·`hp`·무기 `rpm`·`damage`·`magazineSize`·`reloadMs`)는 랭킹 시즌을 끊는다 (`ranking.md` "점수 비교 가능성"). v3·v4 배포 때 랭킹 기록을 정리했다

## 스테이지 (SGL-02)

```json
{ "code": "1-2", "chapter": 1, "order": 2, "name": "둘러싸임",
  "waves": [ { "enemies": [ { "code": "DUMMY", "count": 3 } ] }, { "enemies": [ { "code": "DUMMY", "count": 4 } ] } ],
  "stars": { "minHpRatio": 0.5, "minAccuracy": 0.7 } }
```

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `code` | string | 스테이지 코드. 영문·숫자·`-`·`_` 1~32자. 진행도·결과 제출에 쓴다 |
| `chapter`, `order` | int | 챕터와 챕터 안 순서 (1부터. `1.0`처럼 소수점이 붙은 정수도 받는다). **(chapter, order) 순서로 앞 스테이지를 깨야 다음이 열린다** |
| `name` | string | 표시용 이름 |
| `waves[].enemies[]` | `{code, count}` | 웨이브마다 나오는 적 종류(`enemies[].code`)와 마릿수(1~200). 웨이브는 1~50개 |
| `stars` | object (선택) | 별 기준. 빼거나 `null`이면 `minHpRatio` 0.5, `minAccuracy` 0.7. 둘 다 0~1 |
| `briefing` | string (선택) | 스테이지 시작 전 작전 브리핑(스토리 대사), 300자 이하. 빼거나 `null`이면 없음 |

- 별: 클리어 1개 + 남은 HP 비율이 `minHpRatio` 이상이면 1개 + 명중률(맞힌 수/쏜 수)이 `minAccuracy` 이상이면 1개 (screens.md 화면 4)
- **v2(2026-12-21 배포)는 임시 구성**: 챕터 1, 스테이지 1-1 ~ 1-5, 적은 모두 `DUMMY`
- **v3(2026-12-22 04:00 KST 배포, 랭킹 시즌 1 시작)**: 적 5종(정찰·저격·돌격·중장갑 드론, 지휘 기체)과 챕터 1 재구성(1-1 기본 → 1-2 저격 → 1-3 돌격 → 1-4 중장갑 → 1-5 보스), 스테이지 브리핑. 적 행동 값·점수·구성·대사는 **기획 확정 전 임시 값**
- **v4(2026-12-22 13:00 KST 배포, 랭킹 시즌 2 시작)**: 무기를 `BASIC`(30발) → `P17` 권총(17발)으로. 무기마다 탄창이 다르다(영준님 결정). 피해·연사·장전 시간, 적·스테이지는 v3 그대로

## 값 규칙

서버와 앱이 **같은 규칙**으로 검사한다. 한쪽만 바꾸면, 앱은 거절한 버전을 서버는 쓰게 돼서 스탯이 어긋난다.

- `version` 1 이상 (앱 내장 기본값만 0)
- `weapons`, `enemies`는 하나 이상. `stages`는 배열
- `stages`: 위 "스테이지" 모양. `code`와 (chapter, order)는 겹치지 않고, 웨이브의 적 `code`는 `enemies`에 있어야 한다
- 모든 `code`, `name`은 빈 문자열이 아님. 같은 목록 안에서 `code`는 겹치지 않음
- 무기·적 `code`는 영문 대문자·숫자·`_` 1~32자 (랭킹·스토리 결과와 1:1 FIRE가 이 모양만 받는다)
- `damage`, `rpm`, `magazineSize`, `reloadMs`, `hp`는 1 이상 정수
- `radiusM`은 0보다 큰 수
- 적 `points`는 있으면 1 ~ 100,000 정수, 없으면 100
- 적 행동 값은 위 표의 범위. `rankingWeight`가 1 이상인 적이 하나 이상
- 선택 필드는 **빼기만** 할 수 있다. `null`을 넣으면 그 버전 전체가 규칙 위반으로 빠진다(스테이지 `stars`, `briefing`만 `null` 허용)
- `int` 칸은 소수점 없이 적는다(`3000.0`은 위반). 스테이지의 `chapter`·`order`·`count`만 `1.0` 같은 값을 받는다
- 무기·적 선택 화면(GAME-05 등)이 생기기 전까지 `weapons[0]`이 기본 무기, `enemies[0]`이 기본 적이다

서버는 규칙을 어긴 버전을 건너뛰고 그 아래 올바른 버전을 내려준다 (경고 로그). 앱은 규칙을 어긴 응답·저장본을 버린다.

## 버전 고르기 (서버)

- `published_at`이 있고 지금 시각 이전인 행 중, 값 규칙을 지키는 것 가운데 `version`이 가장 큰 것을 내려준다
- `published_at`이 비었거나 미래인 행은 아직 배포 전이라 내려주지 않는다
- 1:1에서 서버가 연사 속도를 검사할 때도 같은 설정을 쓴다

## 앱이 설정을 고르는 순서

1. 서버 `200` → 받은 설정을 저장하고 쓴다
2. 서버 `304` → 저장본을 쓴다
3. 서버 실패(오프라인, 타임아웃, 5xx, 모양이 이상한 응답) → 저장본을 쓴다
4. 저장본도 없으면 → 앱에 들어 있는 기본값(`src/config/*.default.json`)을 쓴다

모양 검사를 통과하지 못한 설정은 저장하지도 쓰지도 않는다.
