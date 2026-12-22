# 계약: 실시간 연결 (WebSocket / STOMP)

1:1 대결방에서 앱과 서버가 실시간으로 주고받는 방법이다. **대기실**(방 상태, 준비), **경기 진행**(시작, 발사, 명중, 판 결과, 경기 결과), **재접속**이 있다.

- 관련: `docs/spec.md` 실시간 프로토콜, `rooms.md`(방 만들기·입장은 REST), `game-events.md`(FIRE/HIT 모양)
- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본

## 연결

- 주소: `ws://<서버>/ws` (운영은 `wss://`). STOMP 1.2
- **연결을 여는 HTTP 요청에 `Authorization: Bearer <access token>`을 붙인다.** 다른 API와 같은 토큰이다
  - 토큰이 없거나 틀리면 `401`, 탈퇴한 계정이면 `403`으로 연결 자체가 안 된다 (바로 실패)
  - React Native: `new WebSocket(url, [], { headers: { Authorization: 'Bearer ...' } })`를 STOMP 클라이언트의 `webSocketFactory`로 넘긴다
  - 연결 중에 access token이 만료돼도 끊지 않는다. 다시 연결할 때는 새 토큰을 쓴다
- STOMP `CONNECT` 프레임에는 인증 헤더가 필요 없다
- **하트비트(필수):** 서버는 2초마다 신호를 보내고 앱에게도 2초마다 받기를 기대한다. 앱 STOMP 클라이언트의 `heartbeatIncoming`/`heartbeatOutgoing`을 **2000**으로 둔다 (@stomp/stompjs 기본값 10000을 그대로 두지 말 것). 서버는 6초 동안 아무것도 못 받으면 연결을 닫는다. 하트비트를 끈(0) 클라이언트는 조용히 사라져도 끊김을 알 수 없다

## 주소

| 방향 | 주소 | 누가 | 내용 |
| --- | --- | --- | --- |
| 구독 | `/user/queue/room` | 누구나 (나에게만 온다) | 내가 있는 방이 바뀔 때마다 `ROOM_STATE` 또는 `ROOM_CLOSED` |
| 구독 | `/app/rooms/{code}/state` | 그 방에 자리를 잡은 사람 | 구독하자마자 지금 상태 한 번 (`ROOM_STATE` 또는 `ROOM_CLOSED`) |
| 구독 | `/user/queue/errors` | 누구나 (나에게만 온다) | 오류 `ERROR` |
| 구독 | `/user/queue/match` | 누구나 (나에게만 온다) | 경기 진행 메시지 (`MATCH_START`, `ROUND_START`, `HIT`, `SHOT_REJECTED`, `ROUND_END`, `MATCH_END`, `OPPONENT_DISCONNECTED`, `OPPONENT_RECONNECTED`) |
| 구독 | `/app/matches/{matchId}/state` | 그 경기에 나온 사람 (끝난 경기는 누구나, 답은 `MATCH_NOT_FOUND`) | 구독하자마자 지금 경기 상태 한 번 (`MATCH_STATE`). 다시 연결했을 때 |
| 보내기 | `/app/rooms/{code}/ready` | 그 방 사람 | 준비 / 준비 풀기 |
| 보내기 | `/app/matches/{matchId}/fire` | 경기에 나온 사람 | 발사 (`game-events.md` ShotInput) |

- **순서:** `/user/queue/errors` → `/user/queue/room` → `/user/queue/match` → `/app/rooms/{code}/state` 순으로 구독한다. 서버는 한 연결에서 온 프레임을 받은 순서대로 처리한다
- 방 상태는 방 사람에게 **한 명씩 따로** 보낸다. 방에서 나가면(또는 방이 닫히면) 마지막 상태를 한 번 받고 그 뒤로는 오지 않는다
- **앱은 `/app/...`으로만 보낼 수 있다.** 다른 주소로 보낸 프레임은 서버가 버린다
- 그 밖의 주소를 구독하면 받지 않고 `FORBIDDEN` 오류를 보낸다 (연결은 유지)
- 방에 자리를 잡는 것(`POST /rooms/{code}/join`)은 REST다. 자리를 잡은 뒤에 `/app/rooms/{code}/state`를 구독한다

## 서버 → 앱

### ROOM_STATE

```json
{
  "type": "ROOM_STATE",
  "code": "4821",
  "room": {
    "code": "4821",
    "mode": "DUEL",
    "state": "WAITING",
    "version": 7,
    "maxPlayers": 2,
    "players": [
      { "nickname": "게스트10829494", "isHost": true, "isMe": true, "ready": false, "weaponCode": null },
      { "nickname": "게스트48291307", "isHost": false, "isMe": false, "ready": true, "weaponCode": "P17" }
    ],
    "settings": { "wager": "설거지 일주일", "bestOf": 3, "roundSeconds": 90, "evenFooting": false },
    "expiresAt": "2026-12-21T13:30:00Z"
  }
}
```

- 늘 **방 전체 상태**를 보낸다. 앱은 받은 것으로 화면을 통째로 바꾸면 된다
- **`version`:** 방이 바뀔 때마다 1씩 커진다. 동시에 여러 변경이 일어나면 상태가 뒤바뀐 순서로 도착할 수 있으므로, 앱은 **지금 가진 것보다 `version`이 작은 상태는 버린다**
- `isMe`는 받는 사람 기준이다. 다른 사람의 사용자 id는 주지 않는다 (`rooms.md`와 같음)
- 보내는 때: 누가 들어오거나 나감, 규칙이 바뀜, 준비가 바뀜
- 내가 나간 뒤 받는 마지막 상태에는 내가 없다 (`isMe`인 줄이 없음)

### ROOM_CLOSED

```json
{ "type": "ROOM_CLOSED", "code": "4821" }
```

방장이 나가 방이 닫혔다 (또는 지금 상태를 요청했는데 방이 없다). 앱은 대기실을 닫는다.

### ERROR (`/user/queue/errors`)

```json
{ "type": "ERROR", "code": "UNKNOWN_WEAPON", "message": "없는 무기입니다" }
```

| code | 언제 |
| --- | --- |
| `FORBIDDEN` | 자리를 잡지 않은 방, 없는 주소를 구독함. 그 구독은 받지 않는다 (연결은 유지) |
| `ROOM_NOT_FOUND` | 없거나 끝난 방 |
| `NOT_IN_ROOM` | 그 방에 들어와 있지 않음 |
| `ROOM_NOT_WAITING` | 이미 시작한 방 |
| `UNKNOWN_WEAPON` | 지금 배포된 설정(`GET /config/game`)에 없는 무기 |
| `MATCH_NOT_FOUND` | 진행 중인 경기가 아닌데 발사함 (끝났거나 없는 경기) |
| `BAD_REQUEST` | 보낸 메시지 모양이 틀림 (예: `"ready": "maybe"`) |
| `INTERNAL_ERROR` | 서버 오류. 잠시 후 다시 |

## 앱 → 서버

### 준비 `/app/rooms/{code}/ready`

```json
{ "ready": true, "weaponCode": "P17" }
```

- `ready: true`면 `weaponCode`가 필요하다. 지금 배포된 설정에 있는 무기만 된다
- `ready: false`면 준비를 풀고 고른 무기도 비운다 (`weaponCode`는 무시)
- 결과는 방 사람 모두에게 `ROOM_STATE`로 간다. 실패하면 나에게만 `ERROR`
- **방장이 규칙을 바꾸면 모두의 준비가 풀린다** (바뀐 규칙을 보고 다시 준비하도록)

## 경기 진행

**명중·HP·점수·승패는 서버만 정한다.** 앱은 "쐈다"와 측정값만 보내고, 아래 메시지를 받은 대로 화면에 반영한다 (CLAUDE.md 원칙 1).

### 흐름

1. 방 두 사람이 모두 준비(READY)하면 서버가 바로 시작한다. 먼저 `ROOM_STATE`(`state: PLAYING`, `matchId`)가 가고, 이어서 경기 메시지가 간다
   - 그 사이에 누가 나갔거나, 준비한 뒤 설정이 바뀌어 고른 무기가 사라졌으면 경기를 열지 않는다. 방은 `WAITING`으로 돌아가고 모두의 준비가 풀린다 (`ROOM_STATE`로 알림)
2. 두 사람에게 `MATCH_START`, 이어서 `ROUND_START` (카운트다운 3초)
3. `startsAt`부터 `endsAt`까지 발사를 받는다. 명중이면 두 사람에게 `HIT`
4. 한쪽 HP가 0이 되거나 시간이 다 되면 `ROUND_END`. 쉬는 시간(3초) 뒤 다음 `ROUND_START`
5. 한쪽이 과반(3판이면 2판)을 이기면 `MATCH_END`. 방 `state`는 `FINISHED`가 되고 5분 뒤 사라진다
6. 경기 중에 방을 나가면(`POST /rooms/{code}/leave`) 그 사람이 진다 (`reason: FORFEIT`)

모든 경기 메시지는 **받는 사람 기준**이다: `ME`(나), `OPPONENT`(상대), `DRAW`(비김). 시각은 모두 epoch ms, **서버 시계**다.

**시계 맞추기:** 앱은 `ROUND_START`를 받을 때 `offset = serverTime - 받은 시각(앱 시계)`을 구해 두고, 발사의 `firedAt`을 `앱 시계 + offset`(서버 시계)으로 보낸다. 서버는 `firedAt`이 서버 지금보다 0.5초 넘게 과거이거나 0.3초 넘게 미래면 받지 않는다.

### 서버 → 앱 (`/user/queue/match`)

```json
{ "type": "MATCH_START", "matchId": "…", "code": "4821", "bestOf": 3, "roundSeconds": 90, "playerHp": 100,
  "wager": "설거지 일주일", "evenFooting": false,
  "me": { "nickname": "게스트1", "weaponCode": "P17" }, "opponent": { "nickname": "게스트2", "weaponCode": "P17" },
  "weapon": { "damage": 100, "rpm": 300, "magazineSize": 17, "reloadMs": 1500 } }
```
- `me.weaponCode`: 발사의 `weaponCode`로 이 값을 보낸다
- `weapon`: 이번 경기에서 **내 발사를 판정할 때 쓰는 스탯**. 스탯 통일이면 설정의 첫 무기(기본 무기) 스탯이다. 앱의 연사·탄창 표시는 이 값을 따른다

```json
{ "type": "ROUND_START", "matchId": "…", "round": 1, "serverTime": 1766300000000,
  "startsAt": 1766300003000, "endsAt": 1766300093000, "hp": { "me": 100, "opponent": 100 }, "score": { "me": 0, "opponent": 0 } }
```
- `serverTime`: 서버가 이 메시지를 만든 시각. 앱은 `serverTime - 받은 시각`(위 "시계 맞추기"의 offset)으로 시계 차이를 어림해 카운트다운을 맞춘다. 전송 지연만큼 실제보다 작게 나오므로, 같은 경기 안에서는 가장 큰 값을 쓰면 더 정확하다

```json
{ "type": "HIT", "matchId": "…", "round": 1, "shotId": "…", "target": "OPPONENT", "damage": 100, "remainingHp": 0 }
```
- 명중일 때만 온다. 쏜 사람은 `target: OPPONENT`, 맞은 사람은 `target: ME`. `remainingHp`를 그대로 화면에 쓴다
- 앱의 `ServerHitAuthority`는 이걸 `HitConfirmed`로 넘긴다 (`game-events.md`)

```json
{ "type": "SHOT_REJECTED", "matchId": "…", "shotId": "…", "reason": "TOO_FAST" }
```
- 쏜 사람에게만. 빗나간 발사는 거절이 아니라 아무 메시지도 없다
- 거절 알림은 사람마다 초당 10개까지만 보낸다 (넘으면 알림 없이 버린다)

| reason | 뜻 |
| --- | --- |
| `ROUND_NOT_ACTIVE` | 카운트다운 중, 판이 끝남, 경기가 끝남 |
| `NOT_A_PLAYER` | 이 경기에 나온 사람이 아님 |
| `DUPLICATE` | 이미 받은 `shotId` |
| `WRONG_WEAPON` | 준비할 때 고른 무기와 다름 |
| `TOO_FAST` | 연사 속도(`rpm`)보다 빠름. `firedAt` 간격과 **서버가 받은 시각** 둘 다 본다 (한꺼번에 몰려 오면 3발까지만) |
| `RELOADING` | 탄창(`magazineSize`)을 다 썼고 재장전 시간(`reloadMs`)이 안 지남 |
| `BAD_TIME` | `firedAt`(서버 시계)이 이번 판 시작 전, 서버 지금보다 0.5초 넘게 과거, 0.3초 넘게 미래, 또는 앞 발사보다 이름 |

```json
{ "type": "ROUND_END", "matchId": "…", "round": 1, "winner": "ME", "reason": "KO", "score": { "me": 1, "opponent": 0 } }
```
- `reason`: `KO`(HP 0), `TIME`(시간 끝, HP 많은 쪽 승, 같으면 `DRAW`), `DISCONNECT`(한쪽 연결이 10초 넘게 끊김. 둘 다 끊겼으면 `DRAW`)

```json
{ "type": "MATCH_END", "matchId": "…", "winner": "ME", "reason": "KO", "score": { "me": 2, "opponent": 1 },
  "wager": "설거지 일주일", "stats": { "me": { "shots": 12, "hits": 5 }, "opponent": { "shots": 9, "hits": 3 } } }
```
- `reason`: 마지막 판이 끝난 이유(`KO`, `TIME`, `DISCONNECT`), 또는 `FORFEIT`(상대가 방을 나감)
- 비긴 판만 계속되면 `bestOf × 2`판에서 끝난다. 이긴 판이 같으면 `winner: DRAW`
- 결과는 서버에 저장된다 (`matches`, `match_players`)

```json
{ "type": "MATCH_SAVED", "matchId": "…", "headToHead": { "wins": 3, "losses": 2, "draws": 0 },
  "shareUrl": "https://…/s/aB3dE5fG" }
```
- `MATCH_END` 뒤에, 저장이 끝나면 온다 (보통 바로). 방의 `ROOM_STATE`(`FINISHED`)보다 늦게 올 수 있다
- **안 올 수도 있다** (저장 실패, 그 사이 연결 끊김). 결과 화면에서 몇 초 안에 안 오면 `GET /matches/{matchId}`로 읽는다. 저장이 실패했으면 그것도 404다
- `headToHead`: **둘의 전적** (이번 경기 포함, 받는 사람 기준). 같은 두 사람이 붙은 1:1 경기를 모두 센다
- `shareUrl`: 결과 공유 링크 (`share.md`). 못 만들었으면 `null`
- 결과 카드 이미지는 앱이 그려서 공유한다. 이 링크는 카드와 함께 붙여 보낸다

### 결과 다시 보기 `GET /matches/{matchId}`

REST, `Authorization` 필요. 앱을 다시 켰을 때 결과 화면(화면 18)을 다시 그리는 데 쓴다.

```json
{ "matchId": "…", "winner": "ME", "reason": "KO", "bestOf": 3, "wager": "설거지 일주일", "endedAt": "2026-12-22T…Z",
  "me": { "nickname": "게스트1", "weaponCode": "P17", "roundsWon": 2, "shots": 12, "hits": 5 },
  "opponent": { "nickname": "게스트2", "weaponCode": "P17", "roundsWon": 1, "shots": 9, "hits": 3 },
  "headToHead": { "wins": 3, "losses": 2, "draws": 0 }, "shareUrl": "https://…/s/aB3dE5fG" }
```
- 경기에 나온 사람만 볼 수 있다. 아니면(없는 경기 포함) `404` `{ "code": "MATCH_NOT_FOUND" }`
- 탈퇴한 상대의 닉네임은 "탈퇴한 사용자"

### 재접속

연결이 끊겨도(앱 전환, 네트워크 흔들림) **10초 안에 다시 붙으면 그대로 이어서 한다.** 넘으면 그 판은 진다 (스펙 비기능 요구사항).

1. 서버가 한 사람의 연결이 모두 끊긴 것을 알면, 상대에게 `OPPONENT_DISCONNECTED`를 보낸다
   ```json
   { "type": "OPPONENT_DISCONNECTED", "matchId": "…", "graceMs": 10000, "lossAt": 1766300050000 }
   ```
   - 서버가 끊김을 아는 데 걸리는 시간: 앱이 연결을 닫으면 바로, 네트워크가 조용히 끊기면 하트비트로 6~8초. 10초는 그때부터 센다
   - `lossAt`(서버 시계): 이때까지 안 돌아오면 그 판은 상대(=받는 사람)가 이긴다. 쉬는 시간에 끊기면 `null`이고, 다음 판이 시작될 때 `lossAt`이 든 `OPPONENT_DISCONNECTED`가 다시 온다
2. 앱은 다시 연결(새 토큰으로 `/ws`)한 뒤 `/user/queue/errors` → `/user/queue/room` → `/user/queue/match` → `/app/matches/{matchId}/state` 순으로 구독한다
   ```json
   { "type": "MATCH_STATE", "matchId": "…", "code": "4821", "phase": "LIVE",
     "bestOf": 3, "roundSeconds": 90, "playerHp": 100, "wager": "설거지 일주일", "evenFooting": false,
     "me": { "nickname": "게스트1", "weaponCode": "P17" }, "opponent": { "nickname": "게스트2", "weaponCode": "P17" },
     "weapon": { "damage": 100, "rpm": 300, "magazineSize": 17, "reloadMs": 1500 },
     "round": 2, "serverTime": 1766300040000, "startsAt": 1766300033000, "endsAt": 1766300123000, "nextRoundAt": null,
     "hp": { "me": 60, "opponent": 100 }, "score": { "me": 1, "opponent": 0 },
     "opponentConnected": true, "opponentLossAt": null }
   ```
   - `MATCH_START` 내용도 같이 실어서, 앱이 꺼졌다 켜져도 경기 화면을 다시 그릴 수 있다
   - `phase`: `COUNTDOWN`(판 시작 전), `LIVE`(판 진행 중), `BREAK`(판 사이 쉬는 시간, `nextRoundAt`에 다음 판 카운트다운 시작), `FINISHED`
   - `startsAt`/`endsAt`: 지금(쉬는 시간이면 방금 끝난) 판
   - `opponentLossAt`: 상대가 끊겨 있으면 이때까지 안 돌아올 때 이번 판을 내가 이긴다
   - 진행 중인 경기가 아니면(이미 끝남) 이 구독의 답으로 `ERROR` `MATCH_NOT_FOUND`가 온다. 이때는 방 상태(`FINISHED`)를 본다
3. 상대에게는 `OPPONENT_RECONNECTED`가 간다 (`graceMs: null`)
4. 10초 안에 안 돌아오면 그 판은 `ROUND_END` `reason: DISCONNECT`로 끝난다. 끊긴 채로 다음 판이 시작되면 그 판도 10초 뒤 진다
   - **둘 다 안 돌아오면** 경기를 바로 비김으로 끝낸다 (`MATCH_END` `winner: DRAW`, `reason: DISCONNECT`)
- 다시 연결하면서 옛 연결이 늦게 끊겨도 끊김으로 치지 않는다 (사람마다 연결이 하나도 없을 때만 끊김)
- 진행 중인 경기에 나오지 않은 사람이 `/app/matches/{matchId}/state`를 구독하면 `FORBIDDEN`

### 앱 → 서버 `/app/matches/{matchId}/fire`

```json
{ "shotId": "uuid", "firedAt": 1766300004210, "weaponCode": "P17",
  "measurement": { "angleDeg": 3.2, "distanceM": 4.8, "personDetected": true } }
```
- 모양은 `game-events.md` ShotInput과 같다 (1:1이라 `targetId`는 보내지 않는다)
- 서버 판정 (임시 값, 테스트 후 확정)
  - 명중: `personDetected`이고 `angleDeg`가 0~8도, `distanceM`이 0 초과 30m 이하
  - 시각: `firedAt`은 서버 시계로 바꾼 값. 서버 지금 기준 0.5초 전 ~ 0.3초 뒤만 받는다 (쏘지 않고 모아 둔 발사를 한꺼번에 보내지 못하게)
  - 연사: 앞 발사와 `60000 / rpm`ms 이상 차이 (흔들림 10% 봐줌). 서버가 받은 시각으로도 같은 속도로 묶는다 (한 번에 3발까지 몰려 와도 됨)
  - 탄창: `magazineSize`발을 쏘면 `reloadMs` 이상 쉬어야 한다. 그만큼 쉬면 언제든 탄창이 다시 찬 것으로 본다 (앱이 다 쓰기 전에 재장전해도 된다)
- 모양이 틀리면 `/user/queue/errors`로 `BAD_REQUEST`, 진행 중인 경기가 아니면 `MATCH_NOT_FOUND`

## 메모

- **일시정지는 싱글(스토리·랭킹)만 있다** (2026-12-22). 1:1은 서버 시각(`firedAt`·경기 시간) 기준으로 흐르므로 앱이 시간을 멈추지 않는다. 앱이 뒤로 가면 연결이 끊긴 것으로 보고 재접속 규칙을 따른다
- **UWB 측정값은 앱이 보낸다.** 서버는 연사·탄창·시각으로 피해 속도를 묶을 뿐, 각도 자체가 진짜인지는 알 수 없다 (스펙의 UWB 방식 전제)
- 진행 중인 경기 상태는 서버 메모리에 있다. 서버가 다시 켜지면 진행 중 경기는 사라진다 (match 모듈을 뗄 때 Redis로 옮긴다)
- 플레이어 HP(100)는 아직 `game_configs`에 자리가 없어서 서버 설정(`laserops.match.player-hp`)에 있다

- 서버 메모리 안의 메시지 브로커를 쓴다. 서버를 여러 대로 늘릴 때 외부 브로커(예: RabbitMQ STOMP)로 바꾼다
