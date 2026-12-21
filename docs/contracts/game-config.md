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
    { "code": "DUMMY", "name": "연습용 적", "hp": 100, "radiusM": 0.3 }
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
| `enemies[].code` | string | 적 행동 코드 (모델·디자인은 별도) |
| `enemies[].name` | string | 표시용 이름 |
| `enemies[].hp` | int | 체력 |
| `enemies[].radiusM` | number | 명중 판정 반지름(m). `game-events.md`의 각도 판정에 쓴다 |
| `stages` | array | 스토리 스테이지 정의. SGL-02에서 채운다. 지금은 빈 배열 |

## 버전 고르기 (서버)

- `published_at`이 있고 지금 시각 이전인 행 중 `version`이 가장 큰 것을 내려준다
- `published_at`이 비었거나 미래인 행은 아직 배포 전이라 내려주지 않는다
- 1:1에서 서버가 연사 속도를 검사할 때도 같은 설정을 쓴다

## 앱이 설정을 고르는 순서

1. 서버 `200` → 받은 설정을 저장하고 쓴다
2. 서버 `304` → 저장본을 쓴다
3. 서버 실패(오프라인, 타임아웃, 5xx, 모양이 이상한 응답) → 저장본을 쓴다
4. 저장본도 없으면 → 앱에 들어 있는 기본값(`src/config/*.default.json`)을 쓴다

모양 검사를 통과하지 못한 설정은 저장하지도 쓰지도 않는다.
