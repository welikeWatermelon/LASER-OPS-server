# 계약: 실시간 연결 (WebSocket / STOMP)

1:1 대결방에서 앱과 서버가 실시간으로 주고받는 방법이다. 지금은 **대기실**(방 상태, 준비)까지 있고, 경기 진행(시작, FIRE, HIT, 판 결과)은 다음 작업에서 이 문서에 더한다.

- 관련: `docs/spec.md` 실시간 프로토콜, `rooms.md`(방 만들기·입장은 REST), `game-events.md`(FIRE/HIT 모양)
- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본

## 연결

- 주소: `ws://<서버>/ws` (운영은 `wss://`). STOMP 1.2
- **연결을 여는 HTTP 요청에 `Authorization: Bearer <access token>`을 붙인다.** 다른 API와 같은 토큰이다
  - 토큰이 없거나 틀리면 `401`, 탈퇴한 계정이면 `403`으로 연결 자체가 안 된다 (바로 실패)
  - React Native: `new WebSocket(url, [], { headers: { Authorization: 'Bearer ...' } })`를 STOMP 클라이언트의 `webSocketFactory`로 넘긴다
  - 연결 중에 access token이 만료돼도 끊지 않는다. 다시 연결할 때는 새 토큰을 쓴다
- STOMP `CONNECT` 프레임에는 인증 헤더가 필요 없다

## 주소

| 방향 | 주소 | 누가 | 내용 |
| --- | --- | --- | --- |
| 구독 | `/user/queue/room` | 누구나 (나에게만 온다) | 내가 있는 방이 바뀔 때마다 `ROOM_STATE` 또는 `ROOM_CLOSED` |
| 구독 | `/app/rooms/{code}/state` | 그 방에 자리를 잡은 사람 | 구독하자마자 지금 상태 한 번 (`ROOM_STATE` 또는 `ROOM_CLOSED`) |
| 구독 | `/user/queue/errors` | 누구나 (나에게만 온다) | 오류 `ERROR` |
| 보내기 | `/app/rooms/{code}/ready` | 그 방 사람 | 준비 / 준비 풀기 |

- **순서:** `/user/queue/errors` → `/user/queue/room` → `/app/rooms/{code}/state` 순으로 구독한다. 서버는 한 연결에서 온 프레임을 받은 순서대로 처리한다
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
      { "nickname": "게스트48291307", "isHost": false, "isMe": false, "ready": true, "weaponCode": "BASIC" }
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
| `BAD_REQUEST` | 보낸 메시지 모양이 틀림 (예: `"ready": "maybe"`) |
| `INTERNAL_ERROR` | 서버 오류. 잠시 후 다시 |

## 앱 → 서버

### 준비 `/app/rooms/{code}/ready`

```json
{ "ready": true, "weaponCode": "BASIC" }
```

- `ready: true`면 `weaponCode`가 필요하다. 지금 배포된 설정에 있는 무기만 된다
- `ready: false`면 준비를 풀고 고른 무기도 비운다 (`weaponCode`는 무시)
- 결과는 방 사람 모두에게 `ROOM_STATE`로 간다. 실패하면 나에게만 `ERROR`
- **방장이 규칙을 바꾸면 모두의 준비가 풀린다** (바뀐 규칙을 보고 다시 준비하도록)

## 메모

- 서버 메모리 안의 메시지 브로커를 쓴다. 서버를 여러 대로 늘릴 때 외부 브로커(예: RabbitMQ STOMP)로 바꾼다
- 연결이 끊겼을 때의 처리(10초 안에 다시 붙으면 복귀)는 경기 진행과 같이 만든다
