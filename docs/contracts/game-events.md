# 계약: 발사·명중 이벤트

앱과 서버가 같이 지키는 발사(ShotInput)와 명중 확정(HitConfirmed)의 모양이다. 싱글과 1:1이 **같은 모양**을 쓰고, 누가 명중을 확정하느냐만 다르다.

- 관련: `docs/spec.md` "명중 판정", "실시간 프로토콜", "비기능 요구사항(치트 방지)"
- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포(LASER-OPS)의 `docs/contracts/`는 복사본
- 바꿀 때는 서버 레포의 이 문서를 먼저 고치고, 앱 레포 복사본과 앱 타입(`src/net/protocol.ts`)을 이어서 맞춘다

## 누가 확정하나

| 모드 | ShotInput을 받는 쪽 | HitConfirmed를 만드는 쪽 |
| --- | --- | --- |
| 싱글 | 앱 안의 `LocalHitAuthority` | 앱 (`LocalHitAuthority`) |
| 1:1 | 서버 (WebSocket FIRE) | 서버 (WebSocket HIT) → 앱의 `ServerHitAuthority`가 받아서 넘김 |
| 30명 멀티 | 서버 (WebSocket FIRE) | 서버. 측정값 대신 POSE(위치·방향) 기록으로 판정 |

앱의 게임 코어는 `HitConfirmed`를 받았을 때만 HP를 깎고 대상을 없앤다. 싱글도 이 경로를 그대로 탄다.

## ShotInput (= WebSocket FIRE)

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `shotId` | string (UUID) | 앱이 만든다. 같은 발사가 두 번 처리되지 않게 하는 키 |
| `firedAt` | number (epoch ms) | 발사 시각. 1:1에서는 **서버 시계로 바꾼 값** (`realtime.md` 시계 맞추기). 서버는 0.5초보다 오래된 발사는 받지 않는다 |
| `weaponCode` | string | `game_configs.weapons`의 코드. 서버는 연사 속도 초과 발사를 무시 |
| `measurement.angleDeg` | number | 조준 방향과 대상 방향 사이 각도(도) |
| `measurement.distanceM` | number | 대상까지 거리(m) |
| `measurement.personDetected` | boolean | 카메라에 사람이 잡혔는지 (1:1용, 싱글은 `false`) |
| `targetId` | string, 선택 | 싱글에서 각도 계산에 쓴 대상. 1:1에서는 보내지 않는다 (상대가 한 명) |

1:1에서 `angleDeg`, `distanceM`은 UWB(Nearby Interaction)로 잰 값이다. 싱글에서는 카메라 포즈와 적 위치로 앱이 계산한다.

## HitConfirmed (= WebSocket HIT)

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `shotId` | string | 어떤 발사의 결과인지 |
| `targetId` | string | 맞은 대상 (싱글: 적 id. 1:1은 서버 `HIT` 메시지의 `target`이 `ME`/`OPPONENT`로 오므로, 앱이 나 또는 상대로 바꿔 넣는다) |
| `damage` | number | 깎인 HP |
| `remainingHp` | number | 깎인 뒤 남은 HP. 앱은 이 값을 그대로 화면에 반영 |

빗나간 발사는 HitConfirmed를 만들지 않는다.

## 명중 계산 (각도 방식)

```
dir      = 대상 중심 - 카메라 위치
distance = |dir|
angle    = acos( dot(normalize(dir), cameraForward) )   // 도 단위로
halfCone = atan(radius / distance)

명중: angle <= halfCone
여러 대상이 명중 범위면 distance가 가장 작은 것
```

- 싱글: `radius`는 적 모델의 판정 반지름 (설정 데이터에 둔다)
- 1:1: 서버가 `angleDeg <= 허용 각도`(임시 8도, 테스트 후 확정)인지, `personDetected`인지, 거리(임시 30m 이하), 연사·탄창·`firedAt`을 보고 확정. 자세한 규칙과 메시지는 `realtime.md` "경기 진행"
- 같은 "각도 안이면 명중" 개념이라 판정 테스트 케이스를 앱과 서버가 공유할 수 있다
