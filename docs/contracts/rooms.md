# 계약: 방 만들기·코드 입장·대결 규칙 (DUEL-01, DUEL-02)

1:1 대결방을 만들고, 상대가 4자리 코드나 QR로 들어온다. 방 상태는 서버 Redis에 있고 대기 중에만 산다.

- 관련: `docs/spec.md` DUEL-01, 데이터 모델 Redis(`room:{code}` …), 실시간 프로토콜 / `docs/screens.md` 17 1:1 대결방, 12 멀티 입장
- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본
- 모든 요청에 `Authorization: Bearer <access token>` 필요 (`auth.md`)
- 범위: 만들기, 코드 확인, 자리 잡기, 나가기, 대결 규칙 바꾸기. 준비·시작과 실시간 상태(WebSocket)는 DUEL-04

## 방 모양 (RoomView)

모든 성공 응답의 본문이다.

```json
{
  "code": "4821",
  "mode": "DUEL",
  "state": "WAITING",
  "version": 3,
  "maxPlayers": 2,
  "players": [
    { "nickname": "게스트10829494", "isHost": true, "isMe": true },
    { "nickname": "게스트48291307", "isHost": false, "isMe": false }
  ],
  "settings": { "wager": "설거지 일주일", "bestOf": 3, "roundSeconds": 90, "evenFooting": false },
  "joinUrl": "laserops://join/4821",
  "expiresAt": "2026-12-21T13:30:00Z"
}
```

| 필드 | 설명 |
| --- | --- |
| `code` | 4자리 숫자 문자열 (`0042`처럼 0으로 시작할 수 있다. 숫자로 바꾸지 말 것) |
| `mode` | 지금은 `DUEL`만 |
| `state` | `WAITING`(대기) → `PLAYING`(경기 중) → `FINISHED`(끝남, 5분 뒤 사라짐). 두 사람이 모두 준비하면 서버가 시작한다 (`realtime.md`) |
| `version` | 방이 바뀔 때마다 1씩 커진다. 실시간 `ROOM_STATE`와 같은 값 (`realtime.md`) |
| `players` | 방장이 맨 앞, 그다음 들어온 순서. 사람마다 `nickname`, `isHost`, `isMe`, `ready`. 다른 사람의 사용자 id는 주지 않는다 |
| `settings` | 대결 규칙. 아래 "PATCH /rooms/{code}/settings" 참고. 새 방은 `wager` `""`, `bestOf` 3, `roundSeconds` 90, `evenFooting` false |
| `joinUrl` | QR과 카톡 공유에 넣는 링크. 지금은 앱 딥링크 `laserops://join/{code}`. 도메인이 생기면 https 링크로 바뀐다 (앱이 없으면 스토어로 보내기 위해) |
| `expiresAt` | 이때까지 아무도 안 들어오면 방이 사라진다. 누가 들어올 때마다 30분으로 다시 늘어난다 |

## POST /rooms

```json
{ "mode": "DUEL" }
```

| 응답 | 언제 |
| --- | --- |
| `201 Created` RoomView | 새 방. 만든 사람이 방장으로 들어가 있다 |
| `400` `{ "code": "BAD_REQUEST" }` | `mode`가 없거나 `DUEL`이 아님 |
| `503` `{ "code": "ROOM_CODE_EXHAUSTED" }` | 빈 코드를 못 찾음 (동시에 방이 아주 많을 때). 잠시 후 다시 |

- **한 사람은 방 하나에만 있을 수 있다.** 다른 방에 있었으면 거기서 나온다. 그 방의 방장이었으면 그 방은 닫힌다
- 방 만들기를 연달아 눌러도 방은 하나만 남는다

## GET /rooms/{code}

코드를 입력했을 때 들어가기 전에 확인하는 용도.

| 응답 | 언제 |
| --- | --- |
| `200 OK` RoomView | 있는 방. `players` 수와 `maxPlayers`로 꽉 찼는지 보여준다 |
| `404` `{ "code": "ROOM_NOT_FOUND" }` | 없거나 끝난 방, 또는 4자리 숫자가 아닌 코드 |

## POST /rooms/{code}/join

자리 잡기. 본문 없음.

| 응답 | 언제 |
| --- | --- |
| `200 OK` RoomView | 들어감. **이미 들어와 있으면 그대로 200** (재시도 안전) |
| `404` `{ "code": "ROOM_NOT_FOUND" }` | 없거나 끝난 방 |
| `409` `{ "code": "ROOM_FULL" }` | 자리가 없음. 마지막 자리에 동시에 들어와도 한 명만 들어간다 |
| `409` `{ "code": "ROOM_NOT_WAITING" }` | 이미 시작했거나 끝난 방 |
| `409` `{ "code": "ALREADY_IN_OTHER_ROOM" }` | 다른 방에 들어가 있음. 그 방에서 `leave`하고 다시 |

## PATCH /rooms/{code}/settings

대결 규칙 바꾸기 (DUEL-02). **방장만**, 시작 전에만. 바꿀 항목만 보낸다.

```json
{ "wager": "설거지 일주일", "bestOf": 3, "roundSeconds": 90, "evenFooting": true }
```

| 필드 | 허용 값 | 설명 |
| --- | --- | --- |
| `wager` | 0~40자 | 내기 내용. `""`이면 내기 없음. 아래 "내기 내용 정리" 참고 |
| `bestOf` | 1, 3, 5 | 몇 판 중 과반을 먼저 이기면 승리. 3이면 3판 2선승 |
| `roundSeconds` | 60, 90, 120 | 한 판 제한 시간(초) |
| `evenFooting` | true / false | 켜면 해금한 무기와 상관없이 둘 다 같은 스탯 (설정의 첫 무기, 즉 기본 무기 스탯) |

- 타입이 틀리면 400 (`"bestOf": "3"`, `"evenFooting": 1`처럼 문자열 숫자나 0/1을 바꿔 받지 않는다)

### 내기 내용 정리

서버가 저장하기 전에 아래 순서로 정리한다. 앱도 입력칸에서 같은 기준으로 글자 수를 보여주면 된다.

1. 줄바꿈·제어 문자(Unicode 줄·문단 구분자 포함)는 공백으로 바꾼다
2. 보이지 않는 서식 문자(폭 없는 공백, 글자 방향 바꾸기 등)는 지운다. 이모지를 잇는 ZWJ(U+200D)는 남긴다
3. 공백(전각 공백, NBSP 포함)이 여러 개면 하나로, 앞뒤 공백은 뗀다
4. **글자 수는 화면에 보이는 글자 기준**(grapheme)으로 40자까지. 👨‍👩‍👧, 🇰🇷도 1자. 따로 코드 포인트 200개 상한이 있다
5. 짝이 없는 서로게이트 같은 깨진 문자가 있으면 400

| 응답 | 언제 |
| --- | --- |
| `200 OK` RoomView | 바뀜. 보낸 항목만 바뀌고 나머지는 그대로 |
| `400` `{ "code": "BAD_REQUEST" }` | 허용 밖 값. 이때는 아무것도 안 바뀐다 |
| `403` `{ "code": "NOT_HOST" }` | 방장이 아님 |
| `404` `{ "code": "ROOM_NOT_FOUND" }` | 없거나 끝난 방 |
| `409` `{ "code": "ROOM_NOT_WAITING" }` | 이미 시작했거나 끝난 방 |

- 보낸 항목만 저장한다. 방장이 빠르게 연달아 바꿔 요청이 겹쳐도 서로의 변경을 지우지 않는다. 방 만료 시간은 바뀌지 않는다
- 상대는 `GET /rooms/{code}`로 바뀐 규칙을 본다. 실시간으로 알려주는 건 DUEL-04 WebSocket에서
- 내기 내용은 경기가 끝나면 `matches.wager_text`에 남는다

## POST /rooms/{code}/rematch

복수전 (화면 18). 끝난 방(`FINISHED`)을 **같은 사람·같은 규칙**으로 대기(`WAITING`)로 되돌린다. 방에 남아 있는 사람 누구나 누를 수 있다. 본문 없음.

| 응답 | 언제 |
| --- | --- |
| `200 OK` RoomView | 대기로 돌아감. 모두의 준비가 풀리고, 방 만료가 30분으로 다시 늘어난다. **이미 누가 눌러 대기로 돌아가 있어도 200** (둘이 같이 눌러도 된다) |
| `403` `{ "code": "NOT_IN_ROOM" }` | 방에 없는 사람 (다른 방으로 옮겨 간 사람 포함) |
| `404` `{ "code": "ROOM_NOT_FOUND" }` | 없는 방 (끝난 뒤 5분이 지나 사라짐, 방장이 나가 닫힘 포함) |
| `409` `{ "code": "ROOM_NOT_WAITING" }` | 새 경기가 이미 시작됨 |

- 방 사람들에게 `ROOM_STATE`(`WAITING`)가 간다
- 상대가 다른 방으로 옮겨 갔으면 그 사람은 빠지고, 대기실에서 새 상대를 기다린다. 방장이 옮겨 갔으면 누른 사람이 방장이 된다
- 방장이 **나가기**를 눌렀으면 방이 이미 닫혀 404다
- 둘 다 다시 준비하면 새 경기가 시작된다 (새 `matchId`)

## POST /rooms/{code}/leave

본문 없음. 항상 `204 No Content` (없는 방, 들어와 있지 않던 사람이어도).

- 손님이 나가면 자리가 빈다
- **경기 중에 나가면 진다** (`realtime.md` FORFEIT)
- 끝난 방(`FINISHED`)에 남아 있어도 다른 방에 들어갈 수 있다
- **방장이 나가면 방이 닫힌다.** 남은 사람이 `GET`하면 404이고, 그 사람은 바로 다른 방에 들어갈 수 있다

## 메모

- 스펙 초안은 입장을 WebSocket `JOIN`으로 적었지만, 자리 잡기는 결과(꽉 참, 없음)를 바로 알려줘야 해서 REST로 뺐다. WebSocket은 DUEL-04에서 "이미 자리를 잡은 사람이 방 실시간 상태를 받는 연결"로 붙인다
- 4자리 코드는 1만 개뿐이라 맞혀서 남의 방을 보거나 들어올 수 있다. 코드를 맞히면 방 사람들의 닉네임이 보인다 (소셜 로그인 닉네임이 실명일 수 있음). 한 사람이 방 하나에만 들어갈 수 있게 막았고, 코드 조회·입장 횟수를 제한한다 (`rate-limit.md`). 방장의 내보내기는 나중에 붙인다
- 서버는 Redis 한 대(단일 노드)를 쓴다는 전제로 만들었다. Redis Cluster로 옮길 때는 키 설계를 다시 한다
