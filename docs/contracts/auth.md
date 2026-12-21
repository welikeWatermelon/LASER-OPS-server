# 계약: 게스트 시작과 토큰 (AUTH-01)

앱을 처음 켜면 서버가 게스트 계정을 만들고 토큰을 준다. 앱은 토큰을 폰에 안전하게 보관했다가, 계정이 필요한 API를 부를 때 쓴다.

- 관련: `docs/spec.md` AUTH-01(게스트 시작), 데이터 모델 `users`, 화면 설계 "1. 로그인"
- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본
- 소셜 로그인(AUTH-02·03), 게스트→소셜 계정 연결(AUTH-04), 로그아웃·탈퇴는 이후 작업에서 이 문서에 추가한다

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

## 공통

- 로그인 없이 부를 수 있는 API: `GET /health`, `GET /actuator/health`(운영 점검용), `GET /config/game`, `POST /auth/guest`, `POST /auth/refresh`
- 공개 API는 `Authorization` 헤더를 아예 보지 않는다. 만료된 access token을 붙여 보내도 정상 처리된다
- `/actuator`의 다른 경로는 로그인해도 막혀 있다
- 나머지는 모두 access token이 필요하다. 토큰 없이 부르면 없는 경로여도 404 대신 401이 온다 (경로가 있는지 알려주지 않기 위해)
- 에러 본문은 모두 `{ "code": "...", "message": "..." }`
