# LRR Viewer — NAS LANraragi 전용 Android 뷰어

NAS에서 컨테이너로 실행 중인 [LANraragi](https://github.com/Difegue/LANraragi)를 Galaxy 폰/태블릿에서
편하게 보기 위한 전용 뷰어입니다. Google Play에 올리지 않고 **GitHub Releases + 앱 내 업데이트**로 배포합니다.

- Mihon(LANraragi 확장)에서 일부 아카이브가 `NumberFormatException: For input string: ""` 로 열리지 않던 문제를
  근본적으로 회피합니다 (서버가 주는 숫자/불리언을 모두 관대하게 파싱).
- **스트리밍 열람**: 아카이브를 통째로 내려받지 않고 페이지 단위로 받아오며, 다음 몇 장을 미리 받아 둡니다.
- 서명된 APK + SHA-256 체크섬 + 서명 인증서 검증을 거치는 자체 업데이트.
- CI에서 CodeQL / Trivy / gitleaks / Android Lint / mobsfscan 보안 점검.

> 개발 메모·설계·트러블슈팅은 [`CLAUDE.md`](CLAUDE.md), [`docs/DESIGN.md`](docs/DESIGN.md),
> [`docs/TROUBLESHOOTING.md`](docs/TROUBLESHOOTING.md), [`docs/PROGRESS.md`](docs/PROGRESS.md),
> 앞으로 할 일은 [`docs/BACKLOG.md`](docs/BACKLOG.md), 실기기 테스트는 [`docs/TEST_CHECKLIST.md`](docs/TEST_CHECKLIST.md) 참고.

## 기능

| 영역 | 내용 |
|---|---|
| 서재 | 검색·태그·카테고리 이동 후 뒤로 가기로 이전 자리 복귀, 썸네일 그리드, 태그 검색(LANraragi 문법 그대로), 카테고리(이름순/서버 순서/드래그 수동 순서), 정렬(추가일/제목/최근 읽음/평점/작가/시리즈/그룹/임의 네임스페이스), 즐겨찾기·평점 N점 이상·신규·미태그·완독 숨김 필터, 무한 스크롤, 당겨서 새로고침, 무작위 열기(필터 적용), 묶음 지원, 읽고 돌아오면 그 책의 카드만 갱신 |
| 서버 스캔·정리 | 설정 → 서버 스캔·정리: 콘텐츠 폴더 재스캔(+N권 표시 → 신규 보기), 미태그 작품에 메타데이터 플러그인 일괄 실행, 썸네일 재생성, 검색 캐시 비우기 (비밀번호가 있는 서버는 API 키 필요. 별점·즐겨찾기 등 다른 쓰기도 같음) |
| 빠른 메뉴 | 서재 카드 길게 누르기, 이어 읽기·기록의 ⋮(길게 누르면 상세): 읽기/이어 읽기·상세·별점·즐겨찾기·카테고리에 추가·신규 표시·완독 표시·처음부터 읽기·기록 삭제 / 리더 마지막 페이지에서 별점 / 페이지 길게 누르기: 공유·저장·썸네일로 지정 |
| 키보드·리모컨 | Rii 미니 키보드·블루투스 키보드·DeX: 방향키/Enter/Space/미디어 키 넘김, Home/End, M 메뉴, G 전체 페이지, W 연속 보기, A 자동 스크롤, Esc 나가기 / 터치패드: 클릭 = 탭, 오른쪽 클릭 = 메뉴, 두 손가락 스크롤 = 넘김 |
| 상세 | 메타데이터, 전체 페이지 화면(썸네일 격자), 진행률, 이어 읽기/처음부터 읽기, 태그 탭 → 검색, 목차(TOC) 점프, 평점(별 5개 → 서버 태그 `rating:N`), 즐겨찾기(서버 북마크 카테고리), 카테고리에 추가, 신규 표시 토글, 서버 재추출, 웹 리더 열기 |
| 뷰어 | 읽기 방향 LTR / RTL(만화) / 세로 넘김 / 가로 연속(끌어서) / 웹툰(하단 바 "연속 보기"로 바로 전환, 연속 스크롤, 세로 스트립은 2048px 밴드로 분할 디코딩, 자동 스크롤·페이지 간격), 가로 모드 양면 보기(표지 단독·가로 페이지 단독), 핀치·더블탭 줌(대형 이미지 서브샘플링, 웹툰은 레이아웃 줌), 화면/가로/세로 맞춤, 배경색, 탭 존(표시된 이미지 기준 좌우 30% 이전/다음·가운데 메뉴), 볼륨 키·키보드 페이지 키, 화면 켜짐 유지, 회전 잠금, 밝기(리더 안에서만)·색 필터(흑백/세피아/따뜻하게), 마지막 페이지에서 다음 권(묶음 순서·제목 번호) 또는 다음 작품 이어가기, 첫 넘김에 메뉴 자동 숨김, 제목 탭 → 상세, 페이지 슬라이더, 목차, 페이지별 재시도, 미리 받기(0~10장, 모바일 데이터는 따로), 몰입 모드(펀치홀 영역 포함) |
| 동기화 | 설정·읽기 기록·작품별 읽기 방향·카테고리 순서·검색 기록을 동기화 파일(Synology Drive/Google Drive 등) 하나로 기기 간 자동 병합, 백업 내보내기/가져오기. 평점·즐겨찾기는 서버에 저장되어 자동 공유 |
| 진행률 | 기기 로컬 기록 + 서버 측 진행률(서버에서 켜져 있을 때) 동기화, 읽기 시작 시 신규 표시 자동 해제 |
| 보안 | 앱 잠금(지문·얼굴·화면 잠금, 다시 잠그기까지 시간 설정), 잠금 시 최근 앱 미리보기 가림, 최근 앱 화면에서 숨기기(스크린샷 차단), API 키 Android Keystore(AES-GCM) 암호화 저장, 키는 설정한 서버 호스트에만 전송되고 화면에 다시 표시되지 않음, 평문 HTTP 차단 옵션, 사용자 설치 CA 신뢰(자체 서명 HTTPS NAS) |
| 업데이트 | GitHub Releases 자동 확인(하루 1회) / 수동 확인, 다운로드 → SHA-256 → 서명 인증서 일치 검증 → 설치. 모바일 데이터에서는 받기 전에 물어봄 |

## 설치 (최초 1회)

1. [Releases](../../releases/latest)에서 `lrr-viewer-vX.Y.Z.apk`를 폰/태블릿에 내려받아 엽니다.
2. "출처를 알 수 없는 앱 설치" 허용 안내가 나오면 **내려받은 앱(브라우저/파일 앱)** 에 대해 1회 허용합니다.
   Play Protect가 "알 수 없는 개발자" 경고를 띄울 수 있습니다. Play 미배포 앱의 정상 동작이며 서명으로 없앨 수 없습니다.
   Galaxy(One UI 6 이상)에서 **자동 차단(Auto Blocker)** 이 켜져 있으면 설치와 앱 내 업데이트가 막힐 수 있습니다.
   설정 → 보안 및 개인정보 보호 → 자동 차단을 잠시 끄거나 예외를 허용하세요.
3. 앱을 열고 NAS의 LANraragi 주소(예: `http://192.168.0.10:3000`)와 필요 시 API 키(서버 설정 → Security)를 입력, **연결 테스트** 후 저장.

이후 업데이트는 **앱 → 설정 → 업데이트**에서 진행합니다. 첫 자체 업데이트 때 "이 앱이 알 수 없는 앱을 설치하도록 허용"을
한 번 켜주면, 이후에는 다시 설치 파일을 찾을 필요 없이 앱 안에서 바로 갱신됩니다(같은 키로 서명되어 데이터 유지).

## 릴리스 (개발자용)

### 1) 서명 키 만들기 — 딱 한 번, 절대 분실 금지
```bash
scripts/generate-keystore.sh            # release.jks 생성 + GitHub Secrets 용 base64 출력
```
키스토어가 바뀌면 기존 설치본 위에 업데이트할 수 없습니다(삭제 후 재설치 필요). 안전한 곳에 백업하세요.

### 2) 서명 비밀 등록 (Settings → Environments → `release` → Environment secrets)
Environment `release`를 만들고 Required reviewers에 본인을 넣은 뒤 등록합니다. 저장소 수준에 같은 이름의 비밀이 있으면 옮긴 뒤 지웁니다
(나머지 권장 설정은 `docs/TROUBLESHOOTING.md` §L-5).

| Secret | 값 |
|---|---|
| `KEYSTORE_BASE64` | `base64 -w0 release.jks` 출력 |
| `KEYSTORE_PASSWORD` | 키스토어 비밀번호 |
| `KEY_ALIAS` | 키 별칭 (스크립트 기본값 `lrrviewer`) |
| `KEY_PASSWORD` | 키 비밀번호 |

### 3) (선택) 모의 실행
Actions → Release → Run workflow에서 `dry_run`을 켜면 임시 키로 서명·검증까지 하고 게시는 하지 않습니다. 워크플로를 고쳤을 때 태그 전에 돌립니다.

### 4) 태그를 푸시하고 승인
```bash
git tag v0.1.0
git push origin v0.1.0
```
`Release` 워크플로가 테스트 → Trivy 취약점 게이트 → (Environment 승인) → 서명 빌드 → `apksigner verify` → `SHA256SUMS.txt` 생성 →
GitHub Release 게시까지 수행합니다. 태그는 `vX.Y.Z`만 되며 `-beta.1` 같은 접미사가 붙으면 릴리스되지 않습니다. 앱의 versionName/versionCode는 태그에서 자동 계산됩니다
(`v1.2.3` → `1.2.3`, code `1002003`). 코드에 버전을 적을 필요가 없습니다.

### 로컬 빌드 (Android Studio / PC)
```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
# 릴리스 서명 로컬 테스트: keystore.properties (git 제외) 에 storeFile/storePassword/keyAlias/keyPassword
./gradlew :app:assembleRelease -PappVersionName=0.1.0
```

## 보안 점검 (CI)

`Security Scan` 워크플로(푸시/PR/매주):
- **CodeQL** (java-kotlin, security-extended)
- **Trivy** — 의존성 취약점(`gradle.lockfile`을 CI에서 생성해 스캔), 시크릿, 설정 오류. 수정판이 있는 CRITICAL/HIGH면 실패
- **gitleaks** — Git 히스토리의 비밀 키 유출
- **Android Lint** — SARIF 업로드
- **mobsfscan** — Android 보안 룰 정적 분석
- **Dependency Review** — PR에서 새 의존성 취약점

결과는 저장소 **Security → Code scanning** 탭(공개 저장소/Advanced Security) 또는 각 워크플로의 Artifacts에서 확인합니다.
`Release` 워크플로도 Trivy 게이트를 통과해야 APK를 게시합니다.

## 네트워크/보안 참고
- NAS가 LAN 전용(`http://`)이면 같은 Wi-Fi 또는 VPN(예: Tailscale)에서 사용하세요. 인터넷에 노출된 서버는 HTTPS를 권장하며,
  설정에서 "평문 HTTP 허용"을 끄면 http 연결이 모두 차단됩니다.
- 자체 서명 인증서를 쓰는 HTTPS NAS는 기기에 CA 인증서를 설치하면 동작합니다(사용자 CA 신뢰).
- Synology 역방향 프록시(443, HTTPS)로 노출한 경우 서버 주소에 `https://도메인`만 입력하면 됩니다(포트 생략 = 443, 서브패스는
  `https://도메인/lrr`처럼 그대로). Let's Encrypt 인증서면 추가 설정이 없고, 시놀로지 자체 서명 인증서면 위처럼 CA를 기기에 설치합니다.
  설정에서 "평문 HTTP 허용"을 꺼 두면 실수로 http로 붙는 일을 막을 수 있습니다.
- No-Fun 모드 서버는 API 키가 필수입니다.

## 라이선스
MIT — [LICENSE](LICENSE)
