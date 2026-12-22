# 계약: 계정 — 게스트, 토큰, 소셜 로그인, 닉네임, 탈퇴 (AUTH-01~04)

앱을 처음 켜면 서버가 게스트 계정을 만들고 토큰을 준다. 앱은 토큰을 폰에 안전하게 보관했다가, 계정이 필요한 API를 부를 때 쓴다.

- 관련: `docs/spec.md` AUTH-01(게스트 시작), 데이터 모델 `users`, 화면 설계 "1. 로그인"
- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본

## 토큰 두 개

| 토큰 | 모양 | 수명 | 쓰는 곳 |
| --- | --- | --- | --- |
| access token | JWT (HS256) | 1시간 (서버는 시계 오차 1분까지 허용) | 계정이 필요한 API의 `Authorization: Bearer <access token>` |
| refresh token | 임의 문자열 (서버는 해시만 저장) | 60일 | `POST /auth/refresh`로 새 토큰 쌍을 받을 때만 |

- 앱은 refresh token을 **iOS Keychain / Android Keystore 같은 보안 저장소**에 둔다. **이 기기에서만**, 처음 잠금 해제 뒤부터 읽을 수 있게 저장한다 (백업으로 다른 폰에 옮겨가지 않게. 두 폰이 같은 토큰을 쓰면 서로의 토큰을 무효로 만든다)
- **앱을 지웠다 다시 깔면 게스트 계정은 이어진다고 보장할 수 없다.** Android는 보안 저장소가 같이 지워져 새 게스트가 된다. iOS는 Keychain이 남는 경우가 많지만 Apple이 보장하지 않는다. 계정을 확실히 지키려면 소셜 계정 연결(AUTH-04)이 필요하다
- 게스트 생성 응답을 받기 전에 연결이 끊기면 서버에 쓰이지 않는 게스트 계정이 남을 수 있다 (정리 작업은 나중에)
- access token의 `sub`는 사용자 id(UUID)다. 앱은 JWT 안을 해석하지 않고 그대로 보낸다
- refresh token은 **한 번 쓰면 끝**이다 (회전). 새로 받은 refresh token으로 바꿔 저장한다

## API

### POST /auth/guest

본문 없음. 로그인 없이 부른다.

`201 Created`
```json
{
  "user": { "id": "0b9c...-uuid", "nickname": "게스트48291307", "isGuest": true, "createdAt": "2026-12-21T12:00:00Z" },
  "tokens": {
    "accessToken": "eyJ...",
    "accessTokenExpiresAt": "2026-12-21T13:00:00Z",
    "refreshToken": "q3J8...",
    "refreshTokenExpiresAt": "2027-02-19T12:00:00Z"
  }
}
```

- 부를 때마다 새 게스트 계정이 생긴다. 앱은 **보관한 refresh token이 없을 때만** 부른다
- 닉네임은 `게스트` + 숫자 8자리로 서버가 정한다 (닉네임 변경은 설정 화면 작업에서)

### POST /auth/refresh

```json
{ "refreshToken": "q3J8..." }
```

| 응답 | 언제 |
| --- | --- |
| `200 OK` + 위와 같은 `{ user, tokens }` | 정상. 보낸 refresh token은 이제 못 쓴다 |
| `401` `{ "code": "INVALID_REFRESH_TOKEN" }` | 모르는 토큰, 만료, 이미 쓴 토큰, 탈퇴한 계정 |
| `400` `{ "code": "BAD_REQUEST" }` | 본문이 없거나 `refreshToken`이 비었거나 128자를 넘음 |

- **이미 쓴 refresh token이 다시 오면** 누가 훔쳐 쓴 것으로 보고, 같은 로그인에서 이어진 토큰을 전부 무효로 만든다. 단, 쓴 지 10초 안에 다시 온 건 같은 기기의 중복 요청으로 보고 401만 준다 (이긴 요청이 받은 새 토큰은 살아 있다)
- 앱은 refresh를 **한 번에 하나만** 보낸다. 여러 화면이 동시에 토큰을 달라고 해도 refresh 요청은 하나로 모은다 앱은 401을 받으면 저장한 토큰을 지우고, 게스트를 새로 시작한다 (소셜 계정이 생기면 다시 로그인)
- 앱이 refresh 응답을 받기 전에 끊기면 새 토큰을 못 받고 옛 토큰은 이미 썼으므로 401이 된다. 이 경우도 위와 같이 처리한다

### GET /me

`Authorization: Bearer <access token>` 필요.

| 응답 | 언제 |
| --- | --- |
| `200 OK` `{ "id", "nickname", "isGuest", "createdAt" }` | 정상 |
| `401` `{ "code": "UNAUTHORIZED" }` | 토큰 없음, 만료, 서명 불일치 |

- access token이 만료돼 401이 오면, 앱은 `POST /auth/refresh`로 새 토큰을 받은 뒤 한 번만 다시 부른다
- 계급·해금 정보는 해당 기능을 만들 때 추가한다

### POST /auth/social (AUTH-02·03)

로그인 없이 부른다. 앱이 애플·구글·카카오 SDK로 받은 **OIDC `id_token`**을 보낸다.

```json
{ "provider": "APPLE", "idToken": "eyJ...", "nonce": "앱이 SDK에 넘긴 nonce 원문 (선택)" }
```

| 응답 | 언제 |
| --- | --- |
| `201 Created` `{ user, tokens, "created": true }` | 처음 보는 소셜 계정. 새 정식 계정(`isGuest: false`, 닉네임 `요원` + 숫자 8자리)을 만든다 |
| `200 OK` `{ user, tokens, "created": false }` | 이미 연결된 소셜 계정. 그 계정으로 로그인 |
| `400` `UNKNOWN_PROVIDER` | `provider`가 `APPLE`·`GOOGLE`·`KAKAO`가 아님 |
| `400` `BAD_REQUEST` | 필드 누락, `idToken`이 8192자를 넘음 |
| `401` `INVALID_ID_TOKEN` | 서명·발급자·대상(aud)·만료·nonce 중 하나라도 틀림, **이미 한 번 쓴 id_token** |
| `503` `PROVIDER_NOT_CONFIGURED` | 서버에 그 제공자 키가 아직 없음 |
| `503` `PROVIDER_UNAVAILABLE` | 제공자 공개키를 받아오지 못함 (제공자 장애 등). 토큰이 틀린 건 아니니 잠시 후 다시 |

- 서버는 제공자 공개키(JWKS)로 서명(RS256)을 확인하고, `iss`가 제공자, `aud`가 우리 앱 ID인지, 만료(`exp` 필수, 시계 오차 1분)를 본다. 사용자는 `sub`로 구분한다. **이메일 등 다른 정보는 저장하지 않는다**
- **같은 id_token은 한 번만 쓸 수 있다** (훔친 토큰을 다시 보내는 것 막기). 응답을 못 받아 다시 보내야 하면 SDK에서 새로 로그인해 새 토큰을 받는다
- `nonce`를 보내면 토큰의 `nonce`가 그 원문이나 원문의 SHA-256(hex)과 같아야 한다 (애플은 해시를 SDK에 넘기는 방식이 흔하다). 이 요청과 SDK 로그인을 묶는 용도라 앱은 매번 새 nonce를 만든다
- 구글: Android에서 받은 id_token의 `aud`는 **Web 클라이언트 ID**(SDK에 넘긴 serverClientId)다. 서버 설정에 Web 클라이언트 ID와 iOS 클라이언트 ID를 넣는다
- 카카오는 카카오 로그인 설정에서 **OpenID Connect**를 켜야 `id_token`이 나온다
- 게스트로 쓰던 기기에서 이 API를 부르면 **다른 계정으로 바뀐다** (게스트 기록은 따라오지 않는다). 게스트 기록을 지키려면 아래 계정 연결을 쓴다
- 서버 설정: 환경변수 `APPLE_CLIENT_IDS`(앱 번들 ID), `GOOGLE_CLIENT_IDS`(Web 클라이언트 ID + iOS 클라이언트 ID), `KAKAO_CLIENT_IDS`(네이티브 앱 키). 여러 개는 쉼표로. 비어 있으면 그 로그인은 꺼진다

### POST /auth/link (AUTH-04)

`Authorization` 필요. 본문은 `/auth/social`과 같다. **지금 계정(보통 게스트)에 소셜 계정을 연결한다.** 같은 계정이라 게스트 기록(랭킹·스토리·전적)이 그대로 남는다.

| 응답 | 언제 |
| --- | --- |
| `200 OK` `{ "user": {..., "isGuest": false}, "providers": ["APPLE"] }` | 연결됨 (이미 이 계정에 연결된 같은 소셜이어도 200) |
| `409` `IDENTITY_IN_USE` | 그 소셜 계정이 이미 **다른** LASER OPS 계정에 연결돼 있다. 두 계정 기록을 합치지는 않는다 |
| `409` `PROVIDER_ALREADY_LINKED` | 이 계정에 같은 제공자의 다른 계정이 이미 연결돼 있다 |
| `401` / `400` / `503` | `/auth/social`과 같음 |

- 연결하면 `isGuest`가 `false`가 된다. 토큰은 그대로 쓴다
- `IDENTITY_IN_USE`면 앱은 "그 계정으로 로그인할까요? 지금 게스트 기록은 이 기기에서 볼 수 없게 돼요"처럼 묻고, 원하면 `/auth/social`로 바꾼다

### PATCH /me

`Authorization` 필요. 닉네임 바꾸기.

```json
{ "nickname": "레이저_King" }
```

| 응답 | 언제 |
| --- | --- |
| `200 OK` `{ id, nickname, isGuest, createdAt }` | 바뀜 |
| `400` `BAD_NICKNAME` | 모양이 규칙 밖 (글자·길이) |
| `400` `RESERVED_NICKNAME` | 모양은 맞지만 쓸 수 없는 이름 (아래 "쓸 수 없는 모양"). 모양이 틀리면 `BAD_NICKNAME`이 먼저 |
| `409` `NICKNAME_TAKEN` | 다른 사람이 쓰고 있음. **대소문자만 다른 것도 같은 닉네임** |

- 규칙: 앞뒤 공백을 떼고 NFC로 맞춘 뒤 **한글 완성형·영문·숫자·`_` 2~12자**
- 쓸 수 없는 모양: `게스트…`, `요원` + 숫자만, `탈퇴…`, `운영자…`, `admin…`(대소문자 무관)
- 1시간에 10번까지 (`rate-limit.md`)

### POST /auth/logout

로그인 없이 부른다. 본문 `{ "refreshToken": "..." }`. 항상 `204 No Content` (모르는 토큰이어도).

- 그 refresh token이 속한 로그인(회전으로 이어진 토큰 묶음)을 끝낸다. 다른 기기의 로그인은 그대로
- 앱은 보관한 토큰을 지운다. 게스트였다면 그 계정에는 다시 들어올 수 없으니, 로그아웃 버튼은 소셜이 연결된 계정에서만 보여준다

### DELETE /me (회원 탈퇴)

`Authorization` 필요. `204 No Content`. 이미 탈퇴했으면 `401`.

- 계정에 탈퇴 표시를 하고, **닉네임을 알아볼 수 없는 값으로 바꿔 놓아준다** (다른 사람이 쓸 수 있다)
- 소셜 연결을 지운다. 같은 소셜로 다시 로그인하면 **새 계정**이다
- 모든 refresh token을 무효로 한다. 이미 받은 access token도 다음 요청부터 401이다
- 싱글 기록(랭킹·스토리)을 지운다. 1:1 경기 기록은 상대의 전적이라 남기고, 닉네임은 "탈퇴한 사용자"로 보인다
- 방에 들어가 있었으면 나온다 (경기 중이면 진 걸로)
- **출시 전 필수**: 애플 로그인 계정은 탈퇴 때 애플 토큰 취소(REST `revoke`)가 필요하다 (App Review). 애플 개발자 키가 생기면 붙인다 (서버 이슈로 따로 관리)
- 이미 열려 있는 WebSocket 연결은 끊지 않는다 (방에서는 빠진다). 다시 연결하면 403

## 공통

- 로그인 없이 부를 수 있는 API: `GET /health`, `GET /actuator/health`(운영 점검용), `GET /config/game`, `POST /auth/guest`, `POST /auth/refresh`, `POST /auth/social`, `POST /auth/logout`, `GET /s/{code}`(공유 페이지)
- 공개 API는 `Authorization` 헤더를 아예 보지 않는다. 만료된 access token을 붙여 보내도 정상 처리된다
- `/actuator`의 다른 경로는 로그인해도 막혀 있다
- 나머지는 모두 access token이 필요하다. 토큰 없이 부르면 없는 경로여도 404 대신 401이 온다 (경로가 있는지 알려주지 않기 위해)
- 에러 본문은 모두 `{ "code": "...", "message": "..." }`
