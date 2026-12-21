# LASER OPS 서버

AR 레이저 태그 앱 LASER OPS의 백엔드. 첫 출시 목표는 1:1 대결이다.
앱은 별도 레포 `welikeWatermelon/LASER-OPS`에 있다.

## 스택

- Kotlin + Spring Boot 4.2.1, Gradle Kotlin DSL, JDK 21
- PostgreSQL(오래 남는 데이터, Flyway), Redis(게임 중 상태), WebSocket(STOMP)
- 모놀리식으로 시작하고 패키지로 모듈을 나눈다

## 폴더

```
src/            Spring Boot 프로젝트 (Gradle 루트는 레포 루트)
infra/          로컬 개발용 docker-compose (PostgreSQL, Redis)
docs/           기준 문서
```

## 원칙

1. **화면과 연출은 앱, 승패와 기록은 서버가 확정한다.**
   - 싱글: 앱이 판정하고, 서버는 결과·기록을 검증해서 저장한다
   - 사람끼리 하는 모드(1:1, 멀티): 앱은 "쐈다"와 측정값만 보낸다. 명중·HP·점수는 서버가 확정해서 내려보낸다
   - 앱이 보낸 결과값(HP, 점수)을 그대로 믿지 않는다
2. **1:1이 첫 출시 목표다.** `match` 모듈의 판정 입력은 `docs/contracts/game-events.md`의 ShotInput이다.
3. 무기·적 스탯은 코드에 박지 않는다. `game_configs`에서 관리하고 앱에 내려준다.
4. 지금 단계에서 필요 없는 기능을 미리 만들지 않는다. 범위는 이슈를 따른다.

## 패키지

`com.laserops` 아래. 나중에 `match`만 별도 서버로 뗄 수 있게, 모듈끼리는 서로의 내부 클래스 대신 서비스 인터페이스로만 부른다.

| 패키지 | 역할 |
| --- | --- |
| `auth` | 게스트·소셜 로그인, 토큰, 탈퇴 |
| `config` | 무기·적·스테이지 설정 배포와 버전 (`game_configs`) |
| `single` | 스토리 진행도, 랭킹 기록 제출·검증 |
| `room` | 방 생성, 4자리 코드·QR, 입장 (상태는 Redis) |
| `match` | 실시간 진행, **명중·수류탄 최종 판정**, 점수 (WebSocket) |
| `share` | 결과 카드, 공유 링크 |
| `common` | 에러 응답, 로깅, 시간(Clock) |

- 시간은 `Clock` 빈을 주입해서 쓴다 (발사 시각 검증 테스트를 위해)
- 붙일 순서: `config` → `auth` → `single` → `room`/`match`

## 기준 문서

- `docs/spec.md` — 기획안 명세서 (기능 ID, 판정 로직, 데이터 모델, 실시간 프로토콜, 비기능 요구사항)
- `docs/screens.md` — 화면 설계, 화면별 REST·WebSocket API
- `docs/contracts/` — 앱과 서버가 같이 지키는 계약. **이 레포가 기준본**이고, 앱 레포에는 복사본이 있다
  - 계약을 바꾸면 PR 설명에 "앱 레포 계약 복사본 갱신 필요"라고 적는다
- `spec.md`, `screens.md`는 기획 쪽 원본을 옮긴 것이라 직접 고치지 않는다

## 앱 코드를 봐야 할 때

앱 레포를 옆 폴더에 받아두고 `claude --add-dir ../LASER-OPS`로 읽는다. 앱 레포는 읽기만 하고 고치지 않는다.

## 개발 환경

- Windows. 터미널은 MSYS2 UCRT64(bash) 또는 PowerShell
- 명령어를 안내할 때는 어느 터미널·어느 폴더에서 치는지 항상 적는다. bash에서는 경로 구분자로 `/`를 쓴다
- Gradle: bash에서는 `./gradlew`, PowerShell에서는 `.\gradlew.bat`

## 브랜치·커밋

- `main`은 항상 동작하는 상태. 작업은 브랜치에서 하고 PR로 합친다
- 브랜치: `feature/<기능ID>-<짧은설명>` (예: `feature/CFG-01-game-config`), 버그는 `fix/...`, 설정은 `chore/...`
- 커밋: `<type>(<기능ID 또는 범위>): 내용` (예: `feat(CFG-01): 설정 조회 API`)
  - type: feat, fix, refactor, test, docs, chore
- PR 설명에 관련 이슈(`Closes #번호`)와 확인 방법을 적는다
