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
    { "code": "BASIC", "name": "기본", "damage": 100, "rpm": 300, "magazineSize": 30, "reloadMs": 1500 }
  ],
  "enemies": [
    { "code": "DUMMY", "name": "연습용 적", "hp": 100, "radiusM": 0.3, "points": 100 }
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
| `stages` | array | 스토리 스테이지 정의 (아래 "스테이지"). v1은 빈 배열, v2부터 임시 챕터 1 |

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

- 별: 클리어 1개 + 남은 HP 비율이 `minHpRatio` 이상이면 1개 + 명중률(맞힌 수/쏜 수)이 `minAccuracy` 이상이면 1개 (screens.md 화면 4)
- **v2(2026-12-21 배포)는 임시 구성**: 챕터 1, 스테이지 1-1 ~ 1-5, 적은 모두 `DUMMY`. 적 AI(SGL-01)·기획이 정해지면 새 버전으로 바꾼다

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
