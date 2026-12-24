# 개선 백로그 (BACKLOG)

> 세션 1(2026-10-07) 종료 시점에 "추가로 필요하거나 있으면 좋은 것"을 검토해 정리한 목록.
> **구현은 아직 하지 않았다.** 로컬(Android Studio)에서 착수할 때 이 문서의 항목을 골라 진행하고,
> 끝나면 체크 표시 + `docs/PROGRESS.md` 갱신, 설계가 바뀌면 `docs/DESIGN.md`, 문제를 겪으면
> `docs/TROUBLESHOOTING.md`에 기록한다.
>
> 우선순위: **P0** 첫 릴리스 전후 반드시 · **P1** 체감이 큰 편의 개선 · **P2** 보안/견고성 · **P3** 장기/선택
> 난이도: 하(반나절 이내) · 중(하루 내외) · 상(여러 날, 설계 필요)

---

## P0 — 첫 릴리스 전후 반드시 할 것

### P0-1. 실기기 수동 테스트 (릴리스 빌드로!)
- 왜: 이 세션은 컴파일·단위 테스트·린트·보안 스캔까지만 검증했다. **R8 minify가 켜진 릴리스 APK는
  디버그와 다른 코드**다(kotlinx.serialization/리플렉션 keep 규칙 누락 시 런타임 크래시 가능).
- 어떻게: `docs/TEST_CHECKLIST.md` 순서대로. 반드시 `v0.1.0` 태그로 만든 **서명 릴리스 APK**로 테스트.
  크래시가 나면 Release 자산의 `mapping-vX.Y.Z.txt`로 스택을 복원(`retrace`).
- 난이도: 하(테스트) / 크래시 수정은 상황에 따라.
- 주의: 디버그 빌드는 패키지가 `.debug`라 자체 업데이트 검증이 의도적으로 실패한다. 업데이트 흐름은 릴리스로만 테스트 가능.

### P0-2. 키스토어 생성 · GitHub Secrets · 첫 태그
- `scripts/generate-keystore.sh` → Secrets 4개 → `git tag v0.1.0 && git push origin v0.1.0`.
- 키스토어 백업을 2곳 이상에(비밀번호 관리자 + 오프라인). 분실 시 기존 설치본 위 업데이트 불가.

### ✅ P0-3. Galaxy "자동 차단(Auto Blocker)" 안내 추가 (README) — v0.1.1: `STATUS_FAILURE_BLOCKED` 메시지 구현
- 왜: One UI 6 이상 Galaxy는 **자동 차단**이 켜져 있으면 Play/Galaxy 스토어 외 설치가 막힌다. 첫 설치뿐 아니라
  **앱 내 자체 업데이트(PackageInstaller)도 차단**될 수 있다.
- 어떻게: README 설치 절차에 "설정 → 보안 및 개인정보 보호 → 자동 차단 끄기(또는 설치 후 다시 켜기)" 추가.
  업데이트 실패 시 `UpdateManager.State.Error` 메시지에 자동 차단 힌트 문구를 넣는다(`onInstallResult`에서
  `STATUS_FAILURE_BLOCKED`면 "Galaxy 자동 차단 또는 기기 정책이 설치를 막았습니다" 안내).
- 난이도: 하.

### ✅ P0-4. 웹툰 모드 초대형 세로 이미지(스트립) 처리 — v0.1.2: 2단계(BitmapRegionDecoder 타일링) 구현
- 왜: 웹툰식 아카이브는 한 장이 800×20000px 같은 세로 스트립인 경우가 많다. 현재 웹툰 모드는
  `SubcomposeAsyncImage(fillMaxWidth)`로 **원본 크기 비트맵**을 만들 수 있어(높이 무제한) GPU 텍스처 한계
  (기기별 4096~16384px)나 메모리 한계를 넘으면 빈 화면/"Bitmap too large"/OOM이 난다.
  페이지 넘김 모드는 telephoto가 서브샘플링(타일링)하므로 안전하다.
- 어떻게(2단계):
  1. **빠른 완화**: 웹툰 항목에 Coil `size(Size(screenWidthPx, Dimension.Undefined))` + 최대 높이 캡
     (`Precision.INEXACT`)으로 다운샘플. 화질은 떨어지지만 깨지지는 않는다.
  2. **제대로**: Mihon처럼 **세로로 타일 분할**. 디스크 캐시의 원본 파일을 `BitmapRegionDecoder`로 열어
     높이 ≤ 2048px 조각으로 나눠 LazyColumn 항목을 조각 단위로 구성(`WebtoonPage` → `WebtoonStrip`).
     이미지 치수는 `BitmapFactory.Options.inJustDecodeBounds`로 먼저 읽는다(원본은 Coil 디스크 캐시
     `imageLoader.diskCache?.openSnapshot(url)`에서 가져오면 재다운로드 없음).
  - 대안: 항목마다 telephoto `ZoomableAsyncImage(gesturesEnabled = false)` 사용(서브샘플링 유지). 단, 항목
    높이를 미리 알아야 하므로(치수 선조회) 결국 1차 치수 읽기 로직은 필요.
- 관련 파일: `ui/reader/ReaderScreen.kt` (`WebtoonReader`, `WebtoonPage`), `ReaderViewModel.prefetchAround`.
- 난이도: 1단계 하, 2단계 상.

### ✅ P0-5. 릴리스 전 런타임 점검을 저장소의 스크립트로 (§I-1 재발 방지) — v0.1.9: `scripts/smoke`
- 왜: v0.1.7은 CI를 전부 통과했지만 리더를 열면 죽는 채로 배포됐다. CI는 컴파일·단위 테스트·린트까지만 보고, 코드가 실제로 실행됐는지는 확인하지 않는다.
- 어떻게: 모의 LANraragi 서버 + adb 구동 스크립트(작품 열기, 키·마우스·회전·모드 전환, 매 단계 크래시 버퍼 확인)를 태그 전에 돌린다. 이 PC의 에뮬레이터 함정은 §F-7.
- 남은 것: CI에서 자동 실행(GitHub Actions 에뮬레이터는 느리고 불안정해 보류).

---

## P1 — 체감이 큰 뷰어/서재 편의 기능

### ✅ P1-1. 태블릿 가로 양면 보기(spread) — v0.1.3: `SpreadLayout.kt`, 설정 2개(가로 모드 양면 / 표지 단독)
- 왜: Galaxy Tab 가로에서 한 장만 보면 여백이 크다. 만화는 두 쪽 펼침이 자연스럽다.
- 어떻게: `PagedReader`에서 `spreads = buildSpreads(pages, aspectRatios)`로 (1장|2장) 묶음 리스트를 만들고
  `HorizontalPager(pageCount = spreads.size)`. RTL이면 Row 안에서 [오른쪽=앞 페이지]. 옵션: 표지 단독 시작
  (오프셋 1), 가로로 긴 이미지(aspect > 1)는 단독. 가로 모드·`WindowSizeClass` Expanded일 때만 활성.
  현재 페이지/진행률은 spread의 첫 페이지 인덱스로 환산해 `onPageChanged`.
- 관련: `ReaderScreen.kt`, `AppSettings`(spread 모드/표지 단독 설정), `ReaderSettingsSheet`.
- 난이도: 중. 이미지 치수 선조회(P0-4와 공유) 필요.

### ✅ P1-2. 읽기 방향 자동 감지 (아카이브별 기억은 구현됨) — v0.1.2: 시작 페이지 비율 ≥ 2.5면 웹툰 모드 제안 스낵바
- 구현됨: `reading_progress.readingModeOverride` 컬럼, 바텀바 빠른 전환 = 이 작품만, 설정 시트에 "이 작품만/기본값" 선택.
- 남은 것: 첫 페이지 치수를 읽어 세로/가로 비율 > 2.5면 웹툰 모드 제안(스낵바 "웹툰 모드로 볼까요?").
- 난이도: 하.

### ✅ P1-3. 밝기 · 색 필터(야간/세피아/흑백) · 블루라이트 — v0.1.4: 리더 시트 밝기 슬라이더 + 색 필터 4종(블렌드 방식)
- 어떻게: 리더 설정 시트에 밝기 슬라이더(`window.attributes.screenBrightness` 0.01~1, -1=시스템),
  `ColorFilter.colorMatrix`로 흑백/세피아/따뜻한 색조, 또는 반투명 오버레이 Box(검정/주황)로 어둡게.
  `AppSettings`에 저장.
- 난이도: 하.

### ✅ P1-4. 마지막 페이지에서 "다음 작품" 이어가기 — v0.1.4: `readerQueue` + 마지막 페이지 카드/넘김
- 왜: 시리즈를 연달아 볼 때 서재로 돌아가는 왕복이 번거롭다.
- 어떻게: 리더 진입 시 "컨텍스트 목록"(현재 서재 검색 결과 ID 리스트 또는 탄코본 수록 순서)을 넘긴다
  (`graph`에 `readerQueue: List<String>` 보관). 마지막 페이지 뒤에 "다음: 제목" 카드 페이지를 하나 더 두고 탭하면
  `reader/{nextId}`로 교체(`popUpTo` 현재 리더). 탄코본이면 `/api/tankoubons/{id}/full`의 순서를 사용.
- 난이도: 중.

### ✅ P1-5. 페이지 썸네일 그리드로 점프 — v0.1.5: 서버 페이지 썸네일 생성 대기 후 표시, 구서버는 페이지 이미지 축소
- 어떻게: LANraragi `GET /api/archives/{id}/thumbnail?page=N`(없으면 `POST /api/archives/{id}/files/thumbnails`로
  생성 요청 후 minion 폴링). 바텀바 "격자" 버튼 → `ModalBottomSheet`에 `LazyVerticalGrid`.
- 난이도: 중. 서버 버전에 따라 page 썸네일 미지원일 수 있으니 실패 시 숨김.

### ✅ P1-6. 북마크 / 카테고리에 추가 — v0.1.1: 북마크(즐겨찾기) 토글·필터, v0.1.12: "카테고리에 추가…"(`CategoryPicker`)
- 왜: 서버의 카테고리(정적)로 "나중에 읽기"를 관리할 수 있다. 최신 LRR에는 **북마크 전용 카테고리 링크**가 있다.
- 어떻게: `GET /api/categories/bookmark_link` → 북마크 카테고리 ID. 상세 화면에 북마크 토글 버튼:
  `PUT /api/categories/{catId}/{arcid}` / `DELETE /api/categories/{catId}/{arcid}`. "카테고리에 추가…" 메뉴에
  정적 카테고리 목록(`Category.isDynamic == false`)과 새 카테고리 만들기(`PUT /api/categories`, form `name`).
  모두 🔑 API 키 필요 → 키 없으면 버튼 비활성 + 안내.
- 관련: `LrrApi.kt`(메서드 추가), `ArchiveDetailScreen.kt`.
- 난이도: 중.

### ✅ P1-7. 태그 자동완성 · 최근 검색어 — v0.1.5
- 어떻게: `GET /api/database/stats` → `[{namespace, text, weight}]`를 앱 시작 시 1회 받아 메모리/DataStore 캐시.
  검색창 입력 중 `namespace:` 접두어나 2글자 이상이면 상위 N개 제안 칩. 최근 검색어 10개 DataStore 저장.
- 난이도: 중. 통계가 큰 서버(수만 태그)면 백그라운드 로드 + 간단 인덱스.

### P1-8. 서재 UX 소소한 것들
- 입력 중 디바운스(400ms) 자동 검색 옵션. 리스트 보기(제목·태그 미리보기) ↔ 그리드 토글.
  카드에 추가일 표시. 홈 상단 "계속 읽기" 가로 캐러셀(기록 상위 5개). `SearchPage.skipped > 0`이면
  "N개 항목은 서버 응답 형식 문제로 건너뜀" 칩 표시(원래 문제의 가시화).
- 난이도: 하.

### ✅ P1-9. 키보드/마우스(DeX, 블루투스 키보드) 지원 — v0.1.1: 방향키·Page Up/Down·Space
- 어떻게: `MainActivity.onKeyDown`에 `KEYCODE_DPAD_LEFT/RIGHT`, `PAGE_UP/DOWN`, `SPACE`를 `ReaderKeyEvents`로 라우팅.
  마우스 휠은 Compose 기본 스크롤로 웹툰 모드에서 이미 동작.
- 난이도: 하.

### P1-10. 서버 여러 대(프로필)
- 왜: 집(LAN http) / 외부(Tailscale https) 주소가 다른 경우.
- 준비됨: Room의 모든 레코드가 `serverId`를 가진다(`DEFAULT_SERVER_ID`). 프로필 테이블(`server_profile`) 추가 +
  `ReadingProgressRepository(dao, serverId)`의 serverId를 활성 프로필로 바꾸면 기록이 서버별로 분리된다.
- 어떻게: `AppSettings.activeServerId`, 인터셉터·API는 활성 프로필만 본다. 같은 서버의 LAN/원격 주소 2개는
  **하나의 프로필에 URL 2개**로 두고 연결되는 쪽을 자동 선택(기록 공유).
- 난이도: 중.

### ✅ P1-11. 자동 재시도 · 네트워크 변화 대응 — v0.1.12: 서버로 가는 GET만 2회(TROUBLESHOOTING §M-1)
- 페이지 로드 실패 시 지수 백오프 자동 재시도 2회 후 버튼 노출. Wi-Fi↔LTE 전환 시 OkHttp가 재연결하므로 추가 작업 적음.
- 난이도: 하.

---

## P2 — 보안 · 견고성

### P2-1. (후순위 확정 2026-12-24: 사용자 서버는 Synology DDNS의 Let's Encrypt 공인 인증서 — 핀 불필요. 대신 "사용자 CA 신뢰"를 끄는 설정/제거를 검토) 사용자 CA 전역 신뢰 대신 "서버 인증서/CA 가져오기"(핀 고정)
- 왜: 현재 `<certificates src="user"/>`는 기기의 모든 사용자 CA를 신뢰한다(수용한 위험, mobsfscan·lint 경고).
  앱이 **NAS 인증서(또는 그 CA)만** 신뢰하면 경고 없이 더 안전하다.
- 어떻게: 설정에 "서버 인증서 가져오기": 첫 연결에서 서버 인증서 체인을 받아(`OkHttp` handshake의
  `peerCertificates`) SHA-256 지문을 보여주고 사용자가 확인하면 저장(TOFU). 이후 `OkHttpClient`에
  `sslSocketFactory(customTrustManager)`: 시스템 CA + 저장된 인증서만 신뢰. 지문이 바뀌면 경고.
  네트워크 보안 설정에서 `src="user"` 제거 가능 → 수용 위험 1개 해소.
- 관련: `AppGraph.httpClient`, 새 `data/TrustStore.kt`, `SettingsScreen`.
- 난이도: 중~상. 주의: Coil도 같은 `OkHttpClient`를 쓰므로 한 곳만 바꾸면 됨.

### ✅ P2-2. 앱 잠금(생체 인증) · 스크린샷/최근 앱 미리보기 가리기 — v0.1.6
- 어떻게: `androidx.biometric:biometric` + 설정 토글 "앱 열 때 잠금"(`BiometricPrompt`, 장치 자격 증명 허용).
  `FLAG_SECURE` 토글(설정)로 스크린샷·최근 앱 썸네일 차단(mobsfscan INFO 항목 해소).
- 난이도: 하~중.

### ◐ P2-3. 업데이트 채널 · Wi-Fi 전용 다운로드 · 릴리스 출처 증명 — v0.1.12: Wi-Fi 전용 다운로드. 출처 증명은 미구현, 베타 채널은 제외
- 베타 채널: `GET /repos/{o}/{r}/releases`(prerelease 포함) 선택 옵션. `Version` 비교는 pre-release를 낮게 보므로
  안전. Wi-Fi 전용 다운로드 옵션(`ConnectivityManager`).
- 출처 증명: 워크플로에 `actions/attest-build-provenance`로 APK 증명서 발행(수동 검증용). 앱은 이미
  SHA-256 + 서명 인증서 일치를 검사하므로 필수는 아님.
- 난이도: 하~중.

### ◐ P2-4. 진단 로그 · 크래시 로그(외부 전송 없음) — v0.1.1: 크래시 로그 구현(설정 → 정보), API 오류 링 버퍼는 미구현
- 왜: 실기기에서 문제가 나면 logcat 없이도 원인을 볼 수 있어야 세션 간 디버깅이 빠르다.
- 어떻게: `Thread.setDefaultUncaughtExceptionHandler`로 스택을 `files/crash/`에 저장, 다음 실행 때 설정에
  "최근 크래시 보기/공유". API 오류·파싱 건너뜀을 링 버퍼(최근 200건)로 메모리에 보관하고 "진단 로그 공유"
  (`ACTION_SEND` 텍스트). **외부 서버로 보내지 않는다.**
- 난이도: 하~중.

### P2-5. 테스트 보강
- ✅ 간헐 실패(`LibraryViewModelTest`, `TestMainDispatcher.kt:72`): 공용 규칙 `MainDispatcherRule`로 해결(2026-12-23, TROUBLESHOOTING §K-7). `setMain`을 쓰던 테스트 4개 모두 적용.
- `UpdateManager`의 `GhRelease.toReleaseInfo()`를 internal/top-level로 빼서 단위 테스트(자산 선택, 체크섬 자산,
  draft 제외). `ReaderViewModel.resolveStartPage` 로직 분리 테스트. Compose UI 테스트(실기기/에뮬)는 선택.
- 난이도: 하.

### ◐ P2-6. CI 유지보수
- ✅ (2026-12-23, 묶음 R) CodeQL v4, 모든 액션 최신 메이저 + SHA 고정, Gradle 배포본 체크섬 — TROUBLESHOOTING §L.
- ~~`.mobsf`에 `android_kotlin_intent_redirection`(오탐, §L-3) 무시를 근거와 함께 추가하고 SECURITY.md 표에 기록~~(묶음 A에서 완료) → 남은 것: `security.yml`에서 `--no-fail`을 빼 새 ERROR가 작업을 실패시키게 한다.
- Dependabot PR이 오면 CI 통과 확인 후 병합. 버전 핀(AGP 8.10.1/Gradle 8.14.3/Kotlin 2.1.21)은 **별도 브랜치**에서
  한 번에 올리고 CI로 검증(AGP 9.x는 Gradle 9 요구 → `TROUBLESHOOTING §D` 갱신).
- `lint.xml` 베이스라인 도입으로 의도된 경고(GradleDependency 등) 소음 제거.
- 난이도: 하.

### P2-7. 릴리스 매핑 파일 공개 범위
- 현재 `mapping-vX.Y.Z.txt`를 Release 자산으로 공개한다(개인용이라 무방). 비공개로 두고 싶으면 Actions
  아티팩트로만 보관하도록 `release.yml`의 `files:`에서 제외.

---

## P3 — 장기 · 선택

- **오프라인 보관(핀 고정)**: 스트리밍 요구로 보류. 필요해지면 Coil 캐시와 별도 디렉터리에 전체 페이지를 저장하고
  리더가 로컬 파일을 우선 사용. `/api/archives/{id}/download`(zip)보다 페이지 단위 저장이 리더 재사용에 유리.
- **태블릿 2-pane 레이아웃**(서재 | 상세) with `WindowSizeClass`.
- **딥링크**: `lrrviewer://archive/{id}` 커스텀 스킴(서버 호스트는 가변이라 http 링크 인터셉트는 어려움).
- **여백 자르기(crop borders)**: 가장자리 색 샘플링 → `ContentScale` 대신 `drawWithContent` 클리핑. 계산 비용 주의.
- **다국어(`strings.xml`)**: 현재 UI 문자열은 코틀린에 한국어 하드코딩(개인용). 공개 배포 시 `values-en` 분리.
- ✅ **아이콘 디자인** — v0.1.9: 자주 바탕 만화 쪽 + 테마 아이콘(DESIGN §11). 원본 `C:\dev\app-icons\gen.py`.
- **탄코본 진행률**: `PUT /api/tankoubons/{id}/progress/{page}` 지원(묶음 단위 이어 읽기).
- **서버 "최근 읽음" 탭**: `sortby=lastread`(서버 진행률 추적 켜진 경우)로 다른 기기에서 읽은 것도 표시.

## 세션 2 추가 검토 (2026-10-07, 로컬에서 코드 전수 읽기) — 기존 항목에 없는 것만

**전면 개편 판단: 불필요.** 단일 모듈·수동 DI·MVVM·Room·Coil 3·타입 안전 라우트는 이 규모(4.5k줄)에 맞고, 나중에
비싼 것(저장소 스키마·이미지 스택·라우트)은 세션 1에서 이미 교체했다. 기능이 쌓이기 **전에** 모양을 정해 둘 것은 아래 S-1·S-2 둘뿐.

### ✅ S-1. 페이지 치수(width/height) 캐시 — P0-4·P1-1·P1-2가 공유하는 기반 (구조, 중) — v0.1.2: Room `page_info` + `PageImageStore`
- 왜: 웹툰 스트립 타일링(P0-4), 양면 보기(P1-1), 웹툰 자동 감지(P1-2)가 전부 "레이아웃 전에 이미지 크기를 알아야" 한다.
  셋을 따로 구현하면 치수 조회 코드가 세 벌 생긴다.
- 어떻게: `data/PageInfoRepository`(Room `page_info(serverId, arcid, index, width, height)`) + Coil 디스크 캐시 스냅샷에서
  `inJustDecodeBounds`로 읽는 단일 함수. 리더는 `List<String>`(URL) 대신 `List<Page>(url, index, size?)`를 들고 다닌다.
  Room version 2 + AutoMigration (`app/schemas/1.json`이 커밋돼 있어야 함).

### S-2. 서버 프로필은 "설정 항목이 더 늘기 전에" (P1-10 우선순위 상향 메모)
- `AppSettings`가 `serverUrl/apiKey` 단일 서버 전제라 설정 키가 늘수록 분리 비용이 커진다. LAN/Tailscale 두 주소를 쓸 계획이
  조금이라도 있으면 P1 중 먼저. 계획이 없으면 그대로 둔다.

### ✅ S-3. 웹툰 모드 탭 존이 "항목 단위 점프" (하) — v0.1.1
- `ReaderScreen.onZoneTap` → `jumpEvents` → `WebtoonReader`의 `scrollToItem(p)`. 긴 스트립에서는 한 탭에 화면 몇 개분이 튄다.
- 수정: 웹툰 모드에서는 `listState.animateScrollBy(±viewportHeight * 0.9f)`. 볼륨키도 동일.

### ✅ S-4. 웹툰 줌이 `graphicsLayer` 스케일이라 레이아웃과 분리 (중) — v0.1.3: 레이아웃 줌(가로 스크롤 + 너비 배율)으로 교체
- 확대 상태에서 탭 좌표·스크롤 범위가 실제 콘텐츠와 어긋난다. 타일링 재설계 때 `Modifier.zoomable`(telephoto) 또는
  항목 폭을 실제로 키우는 방식으로 바꾼다.

### ✅ S-5. 자동 업데이트 확인 실패(오프라인)도 "오늘 확인함"으로 기록 (하, 버그) — v0.1.1
- `AppRoot.AutoUpdateCheck`가 `check()` 결과와 무관하게 `lastUpdateCheck = now`. 성공 시에만 갱신하도록.

### ✅ S-6. 서재 무한 스크롤 오프셋 (하, 잠재 버그) — v0.1.1 (`LibraryViewModelTest`)
- `LibraryViewModel.loadMore`가 `start = items.size`인데 `distinctBy { arcid }`로 중복이 빠지면 서버 오프셋과 어긋나 항목이 누락될 수 있다.
  서버 페이지 오프셋을 별도 필드로 추적.

### ✅ S-7. 미리 받기가 현재 페이지와 같은 OkHttp 디스패처를 공유 (중) — v0.1.12: `PageRequestQueue`, 미리 받기 동시 2개
- 느린 NAS/외부망에서 prefetch 3장이 현재 페이지 요청을 늦출 수 있다. 현재 페이지 요청을 먼저 보내고(prefetch는 성공 콜백 뒤),
  또는 `Dispatcher.maxRequestsPerHost`를 2~3으로 제한.

### S-8. 썸네일과 페이지가 디스크 캐시를 공유 (하~중)
- 512MB 캐시를 페이지가 채우면 썸네일이 밀려 서재 스크롤이 매번 재다운로드. 썸네일 전용 소형 `ImageLoader`(64MB) 분리.

### ✅ S-9. 펀치홀/컷아웃 몰입 모드 (하) — v0.1.1
- 리더에서 `window.attributes.layoutInDisplayCutoutMode = SHORT_EDGES`가 없으면 Galaxy 가로 모드에서 컷아웃 쪽에 검은 띠.

### ✅ S-10. 정렬 옵션 확장 (하) — v0.1.1: 평점/작가/시리즈/그룹 + 임의 네임스페이스
- LANraragi `sortby`는 임의 네임스페이스를 받는다(`artist`, `series`, `date_added`…). `SearchQuery.SORT_OPTIONS`에 artist/series 추가.

### S-11. 콜드 스타트: 설정 읽기 + Keystore 복호화를 `runBlocking`으로 메인 스레드에서 (하~중)
- `AppGraph.settingsState` 초기값. 체감되면 스플래시 동안 비동기 로드로 바꾼다. 캐시 크기 설정도 재시작 전까지 미적용(같은 지점).

### ✅ S-12. 서재 카드 길게 누르기 → 빠른 동작 메뉴 (하~중) — v0.1.5: 별점·즐겨찾기·NEW·처음부터 읽기·상세
- ✅ 이어 읽기 줄·기록 항목 길게 누르기도 같은 시트로 통일 + 완독으로 표시/기록에서 삭제 — v0.1.11 후보, `docs/design/2026-12-continue-reading-long-press.md`
- NEW 토글, 카테고리에 추가(P1-6과 연동, ✅ v0.1.12), 기록 삭제. 상세 화면 왕복을 줄인다.

## 세션 2 실기기 피드백으로 추가된 것 (2026-10-07, v0.1.1)
- ✅ 탭 존이 화면이 아닌 **표시된 이미지** 기준(가로 모드 태블릿에서 "이미지 중앙이 아닌데 메뉴가 뜸" 해결). 탭 좌우 30%.
- ✅ 검색 후 뒤로 가기가 앱을 바로 종료 → 필터 초기화 → 탭 복귀 → 종료 순서.
- ✅ 카테고리 이름순(📌 먼저, 자연수 정렬) 기본 + 서버 순서 + 드래그 수동 순서(설정 → 서재).
- ✅ 평점(별 5개, 서버 태그 `rating:N`) + "N점 이상" 필터 + 평점 정렬. ✅ 즐겨찾기(서버 북마크 카테고리) + 필터 칩.
- 남은 아이디어: 카드 길게 눌러 즐겨찾기/평점 바로 바꾸기(S-12와 합침), 평점 반 별(0.5) 지원, 즐겨찾기 카테고리 이름 설정.

## 세션 3 추가 (2026-10-18, v0.1.5 — 다른 뷰어 앱 참고 + 동기화 요청)
- ✅ 기기 간 동기화 파일(설정·기록·작품별 읽기 방향·카테고리 순서·검색 기록) + 백업 내보내기/가져오기.
- ✅ 리더 마지막 페이지 별점, 페이지 길게 누르기(공유/저장/썸네일 지정), 페이지 넘김 애니메이션 설정, 서재 '이어 읽기' 줄.
- ✅ v0.1.6: 웹툰 자동 스크롤, 웹툰 페이지 간격, 서재 목록 보기, 앱 잠금(P2-2).
- ✅ v0.1.7: 가로 연속(끌어서) 모드·연속 보기 버튼, 전체 페이지 화면, 키보드/리모컨/터치패드(Rii i4) 최적화.
- 다음 후보(미구현): 가로 연속 모드의 핀치 줌, 키 매핑 사용자 지정, 여백 자르기(P3), 반 별(0.5) 평점, 삭제 전파(동기화 툼스톤), 시크릿 모드(기록 안 남김), 서버 인증서 핀(P2-1),
  페이지 넘김 모드 자동 넘김(슬라이드쇼), ~~카테고리에 추가 메뉴(P1-6 나머지)~~(v0.1.12).

## 세션 4 추가 (2026-11-04, v0.1.8~v0.1.9 — 태블릿 종료 조사)
- ✅ v0.1.9: TROUBLESHOOTING §I-2~§I-13의 항목(중복 다운로드·캐시 경합, 마우스발 BACK, Rii 재연결 시 재생성, 스크롤 취소로 멈춤, 이중 pop, 첫 키 사라짐, 휠, 양면 탭 존, 큰 페이지 메모리, 재시도, DB 쓰기 실패, 비정상 종료 기록).
- 아직 안 한 것:
  - 양면의 치수 요청(`first-2..last+4`)은 파일 전체를 받는다. "미리 받기 0장"이어도 앞 4쪽을 받으므로 치수만 읽도록(Range 요청 등) 줄이는 안.
  - 프로그레시브 JPEG 여부를 파일 헤더로 판별해, 일반 JPEG는 큰 페이지여도 양옆 슬롯을 유지(지금은 화소 수만 본다).
  - telephoto `decodeRegion`이 null이면 `prepareToDraw` NPE로 앱이 죽는 경로(업스트림 #183, 0.19.0에도 있음). 잘린 JPEG로 시험했을 때는 재현되지 않았다. 코덱이 거부하는 형식(큰 HEIC 등)에서 날 수 있어 수정 버전이 나오면 올린다.
  - 하드웨어 비트맵 타일 할당 실패 시 네이티브 크래시 가능성(코드 근거, 미재현). 이제 크래시 로그에 남으므로 실제로 나면 `allowHardware(false)` 검토.
  - 리더에서 `ACTION_SCROLL`이 Compose까지 오지 않는 이유 규명(§I-6, 지금은 Activity에서 처리해 영향 없음).
  - 키보드로 확대/축소(+/-), 터치패드 확대 방법. 지금 Rii로는 더블 클릭 확대만 가능.
  - 꽉 찬 디스크에서 앱을 새로 시작할 때 Room 첫 쿼리 실패로 종료될 가능성(WAL `-shm` 확장 실패, 현장 보고 있음, 미재현).
  - ✅ v0.1.12(§M-3): 서버가 무응답이면 같은 URL 대기열이 타임아웃(60초)을 직렬로 쌓아 오류 표시가 몇 분 늦을 수 있다. 앞선 요청이 네트워크 오류면 대기 중인 요청도 바로 끝내는 안.
  - 웹툰 타일 여러 개가 함께 실패했을 때 "다시 시도"를 차례로 누르면 페이지 파일을 여러 번 지우고 받는다. 재시도를 페이지 단위로 묶는 안(`tileCache`도 함께 비움).
  - ✅ v0.1.10: 웹툰에서 크기를 아직 모르는 마지막 쪽으로 점프(End·슬라이더)하면 끝에 못 닿고 그 쪽 시작에 멈추던 것(§I-15). 점프 대상 쪽의 크기를 먼저 읽고(최대 3초) 스크롤.
  - 마우스의 실제 뒤로 버튼(엄지 버튼)도 리더에서 메뉴 토글이 된다. One UI의 보조 버튼과 키 이벤트로 구분할 수 없다. 실기기에서 One UI 매핑이 없다고 확인되면 §I-3 처리를 되돌리는 것도 검토.

## 세션 6 추가 (2026-12-16, 설계 세션 — 구현은 하위 에이전트)
- ✅ 설계 문서: `docs/design/2026-12-continue-reading-long-press.md` — 이어 읽기 줄·기록 항목 길게 누르기 → 빠른 메뉴(상세·완독 표시·기록 삭제), 서재 카드와 제스처 통일.
- ✅ 설계 문서: `docs/design/2026-12-server-scan.md` — 설정 → 서버 스캔·정리(콘텐츠 폴더 재스캔, 미태그 작품 플러그인 태깅, 썸네일 재생성, 검색 캐시).
- ✅ 설계 문서: `docs/design/2026-12-library-back-stack.md` — 검색·태그 이동 후 뒤로 가기가 자리를 초기화하는 문제(사용자 보고) → 서재 보기 스택 + 탭 전환 상태 보존. (v0.1.11 후보로 구현)
  - ✅ 칩·평점·정렬도 "이동"으로 본다(묶음 A).
- 보류로 기록: DB 정리(`/api/database/clean`, P2), 앱 쪽 정밀 스캔(모든 작품 `/files`, P3), 페이지 치수 사전 스캔, 플러그인 one-shot 인자 입력(P2).
- 서버 스캔 후속 아이디어(구현 전 검토): 태깅 진행 상태를 디스크에 남겨 앱 재시작 뒤에도 이어 저장하기(지금은 프로세스가 죽으면 남은 결과는 저장 안 됨),
  태깅 대상을 "미태그 전체" 대신 서재에서 고른 작품으로, 태깅 결과 미리보기(덧붙일 태그 확인 후 저장).

## 세션 7 추가 (2026-12-23, 종합 검토 — `docs/design/2026-12-review-v0.1.11.md`)
- ✅ **묶음 A(v0.1.11 태그 전)** — 구현 완료(2026-12-23, `docs/design/2026-12-bundle-a.md`), 실기기·실서버 확인은 TEST_CHECKLIST §9k에 남음: 길게 누르기 = "탭의 반대"(이어 읽기·기록은 상세 직행, ⋮로 완독/삭제) · 보기 스택에 칩·평점·정렬 포함 + 원래 쿼리면 pop + 미제출 글자 + 정렬 유지 + 태그→뒤로가 상세로 ·
  진행률 되감기 F1(리더 새로고침/복원)·F2(이어 읽기·기록이 로컬 쪽 전달) · 스캔: 기본 "새 파일 찾기"(감시자 재시작=차등 스캔), 서재 칩·배너·자동 갱신, 판정 완화, 문구 정정 · ~~프리릴리스 태그 차단~~(묶음 R에서 완료) · 동기화 파일 서버 주소 문구 정정 · TOC 타입 크래시.
- ✅ **묶음 R(CI, 다음 태그 전)** — 코드 쪽 완료(2026-12-23, TROUBLESHOOTING §L), 사용자 작업은 §L-5에 남음: 릴리스 워크플로 액션 SHA 고정·잡 분리·서명 비밀 Environment 이동·`persist-credentials: false`, CodeQL v4, 보안 스캔 실패 은폐 제거. 사용자 작업: 태그 ruleset·불변 릴리스·2FA·키스토어 백업, NAS HTTPS/VPN 후 "평문 HTTP 허용" 끄기.
- ✅ **묶음 B(v0.1.12 "끊기지 않는 읽기")** — 구현 완료(2026-12-24, `docs/design/2026-12-bundle-b.md`), 실기기 확인은 TEST_CHECKLIST §9l: 리더 메뉴 자동 숨김·끝 카드·연속 모드 다음 작품(F4~F6), 다음 권 찾기(F3), 서재 상태(F7~F9, F11), 빠른 메뉴 읽기/완독 + 카테고리에 추가(P1-6 나머지), GET 자동 재시도(P1-11), 보안 L1·L3~L10.
- 묶음 A에서 남긴 것: 스캔 배너의 "보기"로 신규 목록을 본 뒤 뒤로 가면 복원된 서재에는 새 작품이 없다(당겨서 새로고침하면 보임) · 스캔 한도(60초/3분/30초)는 실서버 측정 후 조정 ·
  ~~비밀번호 없는 서버에서 키 없이 쓰기는 스캔·정리 화면만 허용~~(v0.1.12: 모든 화면이 `WriteAccess` 규칙).
- 정렬을 바꾼 뒤 뒤로 가면 이전 정렬이 복원되고 **그 정렬이 다시 저장**된다(지시서대로). 뒤로 가기로 나가는 습관이면 고른 정렬이 재시작 때 남지 않을 수 있으니 실기기 피드백 후 재검토.
- 이후: 시크릿 모드, 저장한 검색(서버 동적 카테고리), 홈 화면 바로가기, NEW 전체 해제, 의존성 핀 갱신(별도 브랜치).
- 사용 환경(2026-12-23 확인): **주로 집 밖에서 읽음** → 자동 재시도·F14·S-7·앱 잠금 보강(L4~L6)을 앞당김, 데이터 절약(종량제 미리 받기·Wi-Fi 전용 업데이트)과 "이 책 미리 받아두기" 설계 후보 추가, 평문 HTTP 위험은 접속 방식 확인 후 등급 결정(검토 문서 §6b).
- 제외로 확정(2026-12-23 사용자): **"이 책 미리 받아두기"/오프라인 저장** — 필요 없음.
- 제외로 확정: 베타 채널, 반 별점, 키 매핑 화면, 작품별 메모, 읽기 통계, DB 정리(`/database/clean` — 파일이 안 보이면 즉시 삭제), 시스템 알림.
- 따로 볼 주제: 진행률 정합성 표+테스트, smoke에 보기 스택/지연·끊김/프로세스 복원/적대적 서버 시나리오, 감시자가 새 파일을 놓치는 원인(inotify), 대형 서재 성능, 키 없는 서버의 쓰기 가정.

## 세션 8 추가 (2026-12-24, 묶음 B 1단계 구현 — `docs/design/2026-12-bundle-b.md`)
- [ ] **진행률 규칙의 충돌 3곳**(DESIGN §5d K1~K3): 완독한 책을 다른 기기에서 다시 읽을 때(K1), 처음부터 다시 읽는 책이 옛 큰 쪽에서 열림(K2), 기록을 지워도 서버 쪽에서 이어짐(K3).
  서버 진행률에는 시각이 없다. 후보: 열기 전에 서버 `lastreadtime`과 로컬 `lastReadAt`을 비교(서버 시계 차이 주의), 기록 삭제 때 서버 진행률을 어떻게 할지 묻기.

- ✅ 묶음 B1.1~B1.3: GET 자동 재시도와 로딩 문구, 더 받기 실패 반복(F14), 카테고리 재로드(F7).
- ✅ 묶음 B1.4~B1.5: 미리 받기 동시 2개(S-7), 같은 URL 대기열의 실패 전파.
- ✅ 묶음 B1.6: 데이터 절약(종량제 미리 받기 장수, 업데이트는 Wi-Fi에서만).
- ✅ 묶음 B5: 보안 L1·L3~L10(TROUBLESHOOTING §M-4~§M-6).
- ✅ 묶음 B2: 메뉴 자동 숨김·끝 카드·연속 모드 다음 작품(F4~F6), 제목 → 상세, 읽기 방향 메뉴.
- ✅ 묶음 B3: 다음 권(묶음 순서 → 제목 번호 → 목록, F3).
- ✅ 묶음 B4: 쓰기 규칙 통일, 돌아온 책만 갱신(F8), 상세 제자리 변경(F11), 빠른 메뉴의 읽기·완독(F12), 카테고리(P1-6), 묶음 안 길게 누르기, 무작위 필터, 검색창 커서(F13), 용어.
- 묶음 B에서 남긴 것:
  - [ ] 제목 뒤에 부제가 붙는 시리즈("제목 3권 - 부제"), 단위가 섞인 시리즈(3권 다음이 "제목 4"), 상/하권은 다음 권으로 찾지 못하고 목록으로 넘어간다. 실제 서재에서 자주 보이면 규칙 추가.
  - [ ] 묶음 상세 화면으로 돌아왔을 때 수록 카드의 진행률은 갱신되지 않는다(빠른 메뉴로 바꾼 것만). 서재의 묶음 카드도 같다.
  - [ ] 빠른 메뉴 시트가 열린 채 별점·즐겨찾기 저장이 실패하면 안내 스낵바가 시트에 가려질 수 있다.
- [ ] "다시 잠그기까지"를 늘릴 때도 인증을 받을지, 서버 주소를 다른 호스트로 바꾸면 저장된 키를 다시 묻게 할지(잠금이 풀린 기기를 쥔 사람 대비. 집 안/밖 주소를 바꿔 쓰면 번거로움).
- [ ] 이 기기에 남은 미래 시각의 읽기 기록 행은 그 책을 다시 읽기 전까지 동기화를 받지 못한다(L3). 실제로 겪으면 DAO에 고치는 쿼리 추가.
- [ ] 그림을 받다가 **본문 중간에** 끊긴 것은 자동 재시도가 안 된다(인터셉터는 응답 헤더에서 끝난다). 자주 보이면 쪽 단위 재시도를 Coil 쪽에 추가.

## 구조 개편으로 처리된 것 (세션 1 후반)
- [x] 기록 저장소 Room 전환 + `(serverId, arcid)` 식별자 — P1-10/P1-2/북마크 등의 기반
- [x] Coil 3 이전(`coil3-compose`, `coil-network-okhttp`, telephoto coil3)
- [x] 타입 안전 내비게이션, ViewModel 의존성 축소(테스트 가능), 리더 파일 분리

## 하지 않기로 한 것 (명시적 보류 — 다시 논의 전까지 유지)
- Google Play 배포, 광고/텔레메트리/외부 크래시 리포팅(개인정보·단순성).
- 아카이브 전체 다운로드 기본값(요구사항이 스트리밍).
- Mihon 확장 포크(원인은 확인했지만 이 앱으로 대체하는 것이 목표).
- Hilt/Koin 도입, 멀티모듈 분리(현 규모에서 이득 없음). ViewModel 생성자 주입 + `AppGraph`로 충분.
