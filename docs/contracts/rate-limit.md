# 계약: 요청 횟수 제한

서버는 한 사람(또는 한 IP)이 짧은 시간에 너무 많이 부르는 것을 막는다 (서버 이슈 #17).
앱은 정상적으로 쓰면 걸리지 않는다. 걸리면 잠시 뒤 다시 시도하게 안내한다.

- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본

## HTTP

넘으면 `429 Too Many Requests`:

```json
{ "code": "TOO_MANY_REQUESTS", "message": "요청이 너무 많아요. 42초 뒤에 다시 시도해 주세요" }
```

`Retry-After` 헤더에 다시 시도할 수 있을 때까지 남은 초가 있다.

| 요청 | 기준 | 한도 |
| --- | --- | --- |
| `POST /auth/guest` | IP | 1시간에 20번 |
| `POST /auth/refresh` | IP | 1분에 30번 |
| `POST /rooms` | 사용자 | 1분에 10번 |
| `POST /rooms` | IP | 1분에 30번 |
| `GET /rooms/{code}` | 사용자 | 1분에 20번 (코드 훑기 방지) |
| `POST /rooms/{code}/join` | 사용자 | 1분에 20번 |
| `POST /ranking/runs` | 사용자 | 10분에 30번 |
| 그 밖의 모든 요청 | 사용자 (로그인 전이면 IP) | 1분에 300번 |

- 시간 창은 고정 창이다 (예: 1분 창이면 매 분 0초에 다시 센다)
- 로그인이 필요한데 토큰이 없는 요청은 제한을 세기 전에 401이 된다
- 서버의 Redis가 죽으면 제한을 걸지 않고 통과시킨다

## WebSocket

- 앱이 보내는 프레임(`SEND`)은 사람마다 **초당 20개, 한 번에 40개까지**. 넘는 프레임은 알림 없이 버린다
- 발사는 이와 별도로 경기 판정에서 무기 연사 속도로 묶는다 (`realtime.md`)

## 메모

- 운영에서 서버 앞에 로드밸런서·프록시를 두면 진짜 IP가 `X-Forwarded-For`로 온다. 그때 `server.forward-headers-strategy`를 켜서 IP 기준 제한이 프록시 IP 하나로 묶이지 않게 한다
