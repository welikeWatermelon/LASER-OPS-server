# 계약: 결과 공유 링크 (DUEL-06)

1:1 경기가 끝나면 서버가 경기마다 공유 링크를 하나 만든다. 앱은 결과 카드 이미지(인스타 스토리 비율)를 직접 그려 이 링크와 함께 공유한다.

- **기준본은 서버 레포(LASER-OPS-server)의 이 파일이다.** 앱 레포의 `docs/contracts/`는 복사본
- 링크는 `MATCH_SAVED.shareUrl`, `GET /matches/{matchId}`의 `shareUrl`로 받는다 (`realtime.md`)

## GET /s/{code}

로그인 없이 열리는 HTML 페이지.

- 결과("게스트1 2 : 1 게스트2"), 승자와 내기 내용, **앱에서 열기** 버튼
- 카톡·인스타 미리보기용 `og:title`, `og:description` 태그
- 없는 코드면 `404` HTML
- 열릴 때마다 서버가 조회 수를 센다 (`share_cards.view_count`, 초대 효과 확인용)

## 설정

| 설정 | 기본값 | 설명 |
| --- | --- | --- |
| `laserops.share.base-url` | `http://localhost:8080/s/` | 링크 앞부분. **도메인이 생기면** `https://도메인/s/`로 바꾼다 |
| `laserops.share.app-url` | `laserops://` | "앱에서 열기" 링크. 스토어 링크가 생기면 앱이 없을 때 스토어로 보내는 유니버설 링크로 바꾼다 |

## 메모

- 결과 카드 이미지 자체는 서버가 만들지 않는다 (앱이 화면을 이미지로 찍어 공유). 서버 이미지 생성은 링크 미리보기 그림이 필요해지면 검토
- 설치 수(`install_count`) 추적은 스토어·딥링크가 정해지면 붙인다
