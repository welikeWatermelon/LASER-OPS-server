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

> 백엔드 세션에서 채울 예정이에요. (`GET /health` 확인 방법 포함)

---

## Claude Code로 작업하기

**UCRT64 터미널**, `/c/projects/LASER/LASER-OPS-server` 폴더에서:

```bash
claude                          # 서버만 볼 때
claude --add-dir ../LASER-OPS   # 앱 코드도 같이 읽어야 할 때 (계약 맞출 때 등)
```

작업 단위는 GitHub 이슈 하나, 브랜치 하나, PR 하나예요.
