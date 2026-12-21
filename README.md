# LASER OPS 서버

AR 레이저 태그 앱 LASER OPS의 백엔드예요. 앱은 [LASER-OPS](https://github.com/welikeWatermelon/LASER-OPS) 레포에 있어요.

- Kotlin + Spring Boot, PostgreSQL, Redis, WebSocket(STOMP)
- 원칙: **승패와 기록은 서버가 확정해요.** 자세한 규칙은 `CLAUDE.md`에 있어요.

---

## 필요한 것

| 설치 | 확인 명령 |
| --- | --- |
| Git, GitHub CLI | `git --version`, `gh --version` |
| JDK 21 (Temurin) | `java -version` |
| WSL2 + Docker Desktop | `docker --version`, `docker compose version` |
| IntelliJ IDEA (무료 버전 충분) | |

Docker Desktop은 실행해서 엔진이 켜져 있어야 `docker` 명령이 동작해요.

## 받기

앱 레포와 같은 폴더 옆에 받아두면 Claude Code가 양쪽을 같이 읽을 수 있어요.

**UCRT64 터미널**, `/c/projects/LASER` 폴더에서:

```bash
git clone https://github.com/welikeWatermelon/LASER-OPS-server.git
```

---

## 로컬 DB·Redis 띄우기

**UCRT64 터미널**, `/c/projects/LASER/LASER-OPS-server/infra` 폴더에서:

```bash
cp .env.example .env      # 처음 한 번 (생략하면 기본값 사용)
docker compose up -d
docker compose ps         # postgres, redis 둘 다 healthy 확인
```

끄기: 같은 폴더에서 `docker compose down` (데이터까지 지우려면 `docker compose down -v`)

PowerShell을 쓸 때는 `C:\projects\LASER\LASER-OPS-server\infra` 폴더에서 같은 `docker compose` 명령을 치면 되고, 복사는 `Copy-Item .env.example .env`예요.

| 서비스 | 주소 | 기본 계정 |
| --- | --- | --- |
| PostgreSQL | localhost:5432 / DB `laserops` | laserops / laserops |
| Redis | localhost:6379 | 없음 |

---

## 서버 실행

먼저 위의 "로컬 DB·Redis 띄우기"로 postgres, redis가 healthy인지 확인해요. DB가 꺼져 있으면 서버가 시작되지 않아요.

**UCRT64 터미널**, `/c/projects/LASER/LASER-OPS-server` 폴더(레포 루트)에서:

```bash
./gradlew test      # 테스트. PostgreSQL은 임베디드로 자동, Redis는 위 docker compose의 redis(6379)를 써요
./gradlew bootRun   # 서버 실행, 끄기는 Ctrl+C
```

PowerShell에서는 `C:\projects\LASER\LASER-OPS-server` 폴더에서 `.\gradlew.bat test`, `.\gradlew.bat bootRun`을 치면 돼요.

테스트할 때 Redis 포트를 바꿨다면 `TEST_REDIS_PORT=포트 ./gradlew test`처럼 넘겨요 (UCRT64).

서버를 켜둔 채로 **새 UCRT64 터미널**(폴더는 아무 데나)에서 확인해요:

```bash
curl http://localhost:8080/health
# {"status":"UP","db":"UP","redis":"UP"}
```

실행 중에 DB나 Redis가 죽어도 200으로 응답하고, 죽은 쪽과 `status`만 `DOWN`이 돼요.

게임 설정(무기·적 스탯)도 같은 터미널에서 확인할 수 있어요:

```bash
curl -i http://localhost:8080/config/game                          # 200 + ETag: "1"
curl -i -H 'If-None-Match: "1"' http://localhost:8080/config/game  # 304 (바뀐 게 없음)
```

모양은 `docs/contracts/game-config.md`에 있어요.

게스트 시작과 내 정보 확인 (같은 터미널):

```bash
curl -s -X POST http://localhost:8080/auth/guest              # 게스트 계정 + 토큰
curl -s http://localhost:8080/me -H "Authorization: Bearer <위 응답의 accessToken>"
```

랭킹 기록 제출·조회는 토큰이 필요해요 (`docs/contracts/ranking.md`):

```bash
curl -s -X POST http://localhost:8080/ranking/runs -H "Authorization: Bearer <accessToken>" -H "Content-Type: application/json" \
  -d '{"runId":"11111111-1111-1111-1111-111111111111","configVersion":1,"weaponCode":"BASIC","bestWave":3,"score":1200,"playMs":90000,"shots":120,"kills":60,"waveDurationsMs":[20000,25000,30000]}'
curl -s "http://localhost:8080/ranking?period=weekly" -H "Authorization: Bearer <accessToken>"   # 주간 상위 50명
curl -s http://localhost:8080/ranking/me -H "Authorization: Bearer <accessToken>"                # 내 순위
```

1:1 대결방 (`docs/contracts/rooms.md`):

```bash
curl -s -X POST http://localhost:8080/rooms -H "Authorization: Bearer <accessToken>" -H "Content-Type: application/json" -d '{"mode":"DUEL"}'
curl -s -X POST http://localhost:8080/rooms/<code>/join -H "Authorization: Bearer <다른 사람 accessToken>"
```

실시간 대기실(WebSocket STOMP, `docs/contracts/realtime.md`)은 `ws://localhost:8080/ws`에 연결할 때 `Authorization: Bearer <accessToken>` 헤더를 붙여요.

로그인 없이 부를 수 있는 건 `/health`, `/actuator/health`, `/config/game`, `/auth/guest`, `/auth/refresh`뿐이고, 나머지는 토큰이 필요해요 (`docs/contracts/auth.md`).

`bootRun`은 `local` 프로필로 실행되고 접속 정보는 `infra/.env.example` 기본값이에요. 서버가 `infra/.env`를 직접 읽지는 않으니, 값을 바꿨다면 같은 이름의 환경변수로 넘겨요 (UCRT64, 레포 루트):

```bash
POSTGRES_PASSWORD=바꾼비밀번호 ./gradlew bootRun
```

토큰 서명 키(`JWT_SECRET`)는 `local` 프로필에 개발용 값이 들어 있어서 로컬에서는 따로 안 넣어도 돼요. **운영 서버에서는 32자 이상 임의 값을 환경변수 `JWT_SECRET`으로 꼭 넣어야 하고**, 없으면 서버가 시작되지 않아요.

---

## Claude Code로 작업하기

**UCRT64 터미널**, `/c/projects/LASER/LASER-OPS-server` 폴더에서:

```bash
claude                          # 서버만 볼 때
claude --add-dir ../LASER-OPS   # 앱 코드도 같이 읽어야 할 때 (계약 맞출 때 등)
```

작업 단위는 GitHub 이슈 하나, 브랜치 하나, PR 하나예요.
