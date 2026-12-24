# 진행 상황 (PROGRESS)

마지막 갱신: 2026-12-24 (세션 8, 클라우드) — 묶음 B 전체(1단계: 진행률 규칙 표·끊기는 망·데이터 절약·보안/잠금, 2단계: 리더 흐름·다음 권·서재/상세/빠른 메뉴) 구현. 태그 전에 로컬 `scripts/smoke`(새 시나리오 `reader_flow`·`library_back`·`flaky`)와 TEST_CHECKLIST §9l 실기기 확인. 그 전: 2026-12-23 (세션 7, 클라우드) — 묶음 A(v0.1.11 후보 보완: 길게 누르기·보기 스택·진행률 되감기·서재 스캔·동기화 문구)와 묶음 R(릴리스 CI) 구현, CI 녹색. **태그 전에 로컬에서 R8 APK로 `scripts/smoke`(`scan` 포함)와 TEST_CHECKLIST §9k(실서버 8개 포함)가 필요하다.** 그 전: 2026-12-16 (세션 6, 클라우드 — 설계 + 하위 에이전트 구현) — v0.1.11 후보 3건 구현(서재 뒤로 가기 보기 스택, 길게 누르기 공용 빠른 메뉴, 서버 스캔·정리), CI·Security Scan 녹색. 릴리스 전 로컬에서 R8 APK로 `scripts/smoke`(`scan` 포함)와 TEST_CHECKLIST §9k 필요. 그 전: 2026-12-03 (세션 5, 로컬 PC) — v0.1.10: 웹툰 End가 크기 모르는 마지막 쪽에 못 닿던 것 수정(§I-15). 같은 날 v0.1.9 마무리: 새 AVD로 `scripts/smoke` 전체 실행(242/245 — 앱 결함 1건 §I-14 수정, 시험 스크립트 가정 오류 2건 수정 §F-7), 앱 아이콘 교체(DESIGN §11). 그 전(2026-11-04, 세션 4) v0.1.9 작업: 태블릿 종료 원인 수정(양면 캐시 경합 §I-2, 세로 넘김 전환 §I-4, 큰 페이지 메모리 §I-5), Rii 입력 수정(휠 §I-6, 첫 키 §I-7, 오른쪽 클릭 §I-3, 재연결), 런타임 점검 도구 `scripts/smoke`. v0.1.8 핫픽스: v0.1.7에서 리더를 열면 앱이 종료되던 `ReaderViewModel` 초기화 순서 NPE 수정(§I-1). 그 전(2026-10-22): 로컬 작업 위치를 `C:\dev\lanraragi-app`으로 이전(Synology 동기화 회피, §F-6). v0.1.7: 가로 연속·연속 보기, 전체 페이지 화면, Rii i4 등 키보드/리모컨/터치패드, 전체 코드 검토 결함 12건 수정. 그 전 v0.1.6: 앱 잠금·최근 앱 숨기기, 웹툰 자동 스크롤·페이지 간격, 서재 목록 보기. 그 전 v0.1.5: 기기 간 동기화 파일·백업, 별점 접근성(카드 빠른 메뉴·리더 마지막 페이지), 페이지 격자·검색 자동완성/기록·이어 읽기·페이지 공유/저장/썸네일 지정·넘김 애니메이션. 다음은 실기기 §9b~§9f 결과 수집.

## 상태 요약
- [x] 요구사항 분석, Mihon 오류 원인 확인, LANraragi API 소스 확인
- [x] 프로젝트 골격 (Gradle 8.14.3 wrapper, AGP 8.10.1, Kotlin 2.1.21, Compose BOM 2025.06.01)
- [x] 데이터 계층: 설정(DataStore+Keystore 암호화), API 클라이언트, 관대한 파싱, 읽기 기록
- [x] UI: 첫 실행 서버 설정, 서재(검색/필터/카테고리/정렬/무한스크롤/무작위), 기록, 상세(태그/목차/탄코본), 설정
- [x] 뷰어: 스트리밍 + 미리받기, LTR/RTL/세로/웹툰, 줌, 탭존, 볼륨키, 슬라이더, 목차, 진행률 동기화
- [x] 자체 업데이트: GitHub Releases 확인 → SHA-256 → 서명 인증서 검증 → PackageInstaller
- [x] 단위 테스트 (파싱 회귀, URL, API MockWebServer, 버전, 체크섬)
- [x] GitHub Actions: CI / Release(서명+체크섬+Trivy 게이트) / Security(CodeQL·Trivy·gitleaks·Lint·mobsfscan)
- [x] 문서: CLAUDE.md, DESIGN, TROUBLESHOOTING, PROGRESS, README, SECURITY
- [x] CI에서 컴파일·테스트·린트 통과 확인 (run 37568970519)
- [x] Security Scan 전 작업 통과 확인 (run 37569641741: CodeQL·Trivy·gitleaks·Lint·mobsfscan ✅)
- [x] 로컬 PC(Windows) 빌드 환경 구성: 한글 경로·인자 파일 인코딩·hosts 역조회 문제 해결(TROUBLESHOOTING §F), `app/schemas/…/1.json` 생성
- [x] 사용자: 키스토어 생성 + GitHub Secrets 등록 (2026-10-07)
- [x] 첫 태그 `v0.1.0` 릴리스 게시 (Release run 37619492446) → [x] 실기기 설치·연결·열람 확인(사용자), 피드백 4건
- [x] v0.1.1: 탭 존(이미지 기준)·뒤로 가기 계층·카테고리 정렬/드래그 순서·정렬 옵션 확장·평점(`rating:N`)·즐겨찾기(북마크)·
      크래시 로그·키보드 키·컷아웃·자동 차단 안내·업데이트 체크/오프셋 버그 수정 — 단위 테스트 39개, Lint 0 errors(로컬)
- [ ] v0.1.1 실기기 테스트 (`docs/TEST_CHECKLIST.md` §9b + 앱 내 업데이트 §8)
- [x] v0.1.2: Room `page_info`(v3) + `PageImageStore`(디스크 캐시 파일·치수·영역 디코딩) + 웹툰 타일링(≤2048px 밴드) + 실제 종횡비
      레이아웃 + 웹툰 모드 제안 스낵바 + 재추출 시 치수 캐시 삭제 — 단위 테스트 43개, Lint 0 errors(로컬)
- [x] v0.1.2 릴리스 게시 (Release run 37748445551)
- [ ] v0.1.2 실기기 테스트 (§5 스트립 항목, §9c)
- [x] v0.1.3: 양면 보기(`SpreadLayout`, 설정 2개) + 웹툰 레이아웃 줌(가로 스크롤 + 너비 배율, 재앵커) — 단위 테스트 47개, Lint 0 errors(로컬)
- [x] v0.1.3 릴리스 게시 (Release run 38905048413)
- [ ] v0.1.3 실기기 테스트 (§9d)
- [x] v0.1.4: 다음 작품 카드/넘김(`readerQueue`, 마지막 3페이지에서 메타데이터 선로드) + 밝기 슬라이더 + 색 필터 4종 — 단위 테스트 49개, Lint 0 errors(로컬)
- [x] v0.1.4 릴리스 게시 (Release run 38954561711)
- [ ] v0.1.4 실기기 테스트 (§9e)
- [x] v0.1.5: 동기화(`data/sync`) + 백업, 카드 빠른 메뉴, 리더 별점 카드, 페이지 격자(P1-5), 자동완성·검색 기록(P1-7), 이어 읽기 줄,
      페이지 공유/저장/썸네일 지정(FileProvider `cache/share/` 재도입), 넘김 애니메이션 — 단위 테스트 56개, Lint 0 errors(로컬)
- [x] v0.1.5 릴리스 게시 (Release run 39117277074)
- [ ] v0.1.5 실기기 테스트 (§9f)
- [x] v0.1.6: 앱 잠금(`AppLock`, BiometricPrompt, FragmentActivity) + FLAG_SECURE, 웹툰 자동 스크롤·간격, 서재 목록 보기 — 단위 테스트 61개, Lint 0 errors(로컬)
- [x] v0.1.6 릴리스 게시 (Release run 39130863433)
- [ ] v0.1.6 실기기 테스트 (§9g)
- [x] v0.1.7: 가로 연속 모드·연속 보기 버튼(`continuousToggle`), 전체 페이지 화면(`PageThumbnailSource`/`PageThumbnailGrid` 공유),
      Rii i4 등 키보드/리모컨/터치패드(`dispatchKeyEvent`, `ReaderKeyEvents.map`), 전체 코드 검토 반영
- [x] v0.1.7 릴리스 게시 (Release run 39692496754)
- [ ] v0.1.7 실기기 테스트 (§9h) — v0.1.7은 리더를 열면 죽으므로 건너뛰고 v0.1.8로 시험
- [x] v0.1.8(핫픽스): 리더를 열면 종료되던 초기화 순서 NPE 수정 + 회귀 테스트 `ReaderViewModelInitTest` (§I-1)
- [x] v0.1.8 릴리스 게시 (Release run 41783026673)
- [x] v0.1.7에서 추가된 리더 경로 전체의 실행 점검(에뮬레이터, `scripts/smoke`): 크래시 3건·기능 결함 다수 발견해 수정 (§I-2~§I-13)
- [x] v0.1.9: 위 수정, telephoto 0.19.0, `SingleFlightInterceptor`, 비정상 종료 기록
- [x] v0.1.9 릴리스 전 전체 실행 점검(2026-12-03, 새 AVD `lrr-tablet` + 폰 크기): 상세 화면 진행률 미갱신(§I-14) 수정, 앱 아이콘 교체(DESIGN §11)
- [x] v0.1.9 릴리스 게시 (Release run 47048666895)
- [x] v0.1.10: 웹툰 점프가 대상 쪽 크기를 먼저 읽고 스크롤(§I-15), `webtoon` 시험이 크기 캐시를 비우고 시작
- [x] v0.1.10 릴리스 게시 (Release run 47053002433)
- [ ] v0.1.11 후보(설계 2026-12-16, `docs/design/`): 이어 읽기·기록 길게 누르기 빠른 메뉴 / 서버 스캔·정리 화면 / 서재 뒤로 가기 보기 스택 — 구현·검토는 Opus 하위 에이전트, 릴리스 태그는 사용자가 로컬 smoke 후
- [x] v0.1.11 릴리스 게시 (2026-12-24, Release run 51488914415 ✅ — 분리된 checks/build/publish 잡의 첫 실제 실행). 태그는 사용자가 GitHub 웹의 릴리스 작성 화면에서 생성(Target = 작업 브랜치, 커밋 `050b5e4` = 검증 커밋 `952a686` + 문서). 서명 인증서 지문이 v0.1.10과 동일, APK SHA-256 = SHA256SUMS 일치 확인. **`scripts/smoke` 미실행 릴리스**(사용자 결정) — 실기기 확인은 TEST_CHECKLIST §9k
- [ ] v0.1.12 후보(설계 2026-12-24, `docs/design/2026-12-bundle-b.md`): 끊기는 망 대응·데이터 절약·보안/잠금 보강(1단계), 리더 흐름·다음 권·빠른 메뉴/카테고리(2단계) — Opus 구현·검토
- [ ] v0.1.11 실기기 확인(§9k): 먼저 이어 읽기 줄·기록·상세의 "이어 읽기"가 읽던 쪽에서 열리는지, 뒤로 가기 자리 복원, 길게 누르기→상세/⋮ 메뉴, 서재 "새 파일 찾기". GitHub 설정(§L-5: release 환경·비밀 이동·태그 규칙)도 미완이면 다음 태그 전에
- [x] **묶음 A**(`docs/design/2026-12-bundle-a.md`): 간헐 테스트 실패 수정(c753cb7) · 길게=상세/⋮=메뉴(fbfb8c3) · 보기 스택 확장·정렬 저장(1b94bab) · 진행률 되감기 F1·F2(8a6f888) ·
      "새 파일 찾기" 스캔 개편·서재 칩/배너(821844d) · TOC 크래시·동기화 파일 userinfo·mobsfscan 오탐 등록(7b15367) — 단위 테스트 133 → 169개, Lint 0 errors
      · 출시 전 검토에서 찾은 BLOCKER 수정: "이어 읽기"가 1쪽에서 열리고 서버 진행률을 내리던 `SavedStateHandle` 키 충돌(TROUBLESHOOTING §K-12)
- [x] **묶음 R**(릴리스 CI 강화): 액션 SHA 고정, 릴리스 3잡 분리, `vX.Y.Z` 태그만, `dry_run`, CodeQL v4, 스캔 실패 은폐 제거 — TROUBLESHOOTING §L
- [x] v0.1.12 묶음 B 1단계: 진행률 규칙 표(DESIGN §5d), GET 자동 재시도·더 받기 멈춤·카테고리 재로드·미리 받기 순서·데이터 절약(§5e), 보안 L1·L3~L10(TROUBLESHOOTING §M). 단위 테스트 173 → 230개
- [x] v0.1.12 묶음 B 2단계(`docs/design/2026-12-bundle-b.md`): 메뉴 자동 숨김·끝 카드·연속 모드 다음 작품·제목 → 상세(2dd72a2) · 다음 권(f7c3619) · 쓰기 규칙 통일·돌아온 책만 갱신(aa29ddd) ·
      빠른 메뉴 읽기/완독·카테고리·무작위 필터·검색창 커서·용어(92f7370). 단위 테스트 230 → 276개
- [x] v0.1.12 출시 전 검토 반영: 닫을 때 옛 쪽이 남던 BLOCKER(898d983, TROUBLESHOOTING §M-11) · 앞 권 제안과 끝 카드 오입력(b502c6e, §M-12) · 그 밖(f99ae99, §M-13). 단위 테스트 276 → 288개. 미룬 10건은 BACKLOG 세션 7
- [x] v0.1.12 릴리스 게시 (2026-12-24, Release run 51551187756 ✅). 태그는 사용자가 GitHub 웹에서 생성, 커밋 `2c7d4b9`(CI 51511587367 / Security Scan 51511587316 / 모의 실행 51511585038 ✅). 서명 인증서 지문이 v0.1.11과 동일, APK SHA-256 = SHA256SUMS 일치 확인. **`scripts/smoke`·실기기 미확인 릴리스** — v0.1.11도 실기기 결과를 아직 받지 못함
- [ ] v0.1.12 실기기 확인(TEST_CHECKLIST §9l "먼저 볼 것"): 모바일 데이터에서 서재→책 열기→10쪽, API 키 유지, 앱 잠금, 끊김 복구, 닫은 뒤 이어 읽기 위치, 끝에서 두 번 눌러 다음 책, 다음 권 제안. **폰·태블릿을 모두 올린 뒤 동기화**
- [ ] 사용자: 다음 태그 전에 GitHub 설정(TROUBLESHOOTING §L-5: Environment `release`·비밀 이동·태그 ruleset·불변 릴리스·2FA·키 백업)
  - [x] 서버 스캔·정리 화면(`ServerScanController`/`ServerScanScreen`/`ServerScanRoute`): 재스캔·태깅(앱이 결과 저장)·썸네일·검색 캐시, `LibraryRequest.NewOnly`, 모의 서버·`smoke_scan.py` (단위 테스트 +12) — 실서버·에뮬레이터 미확인
  - [x] 이어 읽기·기록 길게 누르기 → 공용 빠른 메뉴(`ArchiveQuickController`, 완독 표시·기록 삭제·축소 시트), `HistoryViewModel` (단위 테스트 +13) — 실기기 §9k 미확인
  - [x] 서재 뒤로 가기 보기 스택 + 홈 탭 상태 보존 + `pendingLibraryRequest` (단위 테스트 +8, `LibraryViewModelTest`) — 실기기 §9k 미확인
- [ ] v0.1.9 실기기 테스트 (§9i, 특히 Rii 오른쪽 클릭의 삼성 동작)
- [ ] 실기기 피드백 반영 (제스처 감도, 웹툰 모드 줌, 탭존 비율 등)

## 다음 세션이 할 일 (우선순위)
1. ~~키스토어·secrets·`v0.1.0` 릴리스~~ 완료. `main`은 작업 브랜치와 동일(fast-forward 유지).
1b. v0.1.1~v0.1.5 실기기 피드백 수집 → 수정. 다음 후보는 BACKLOG "세션 3 추가"의 미구현 목록(웹툰 자동 스크롤, 목록 보기, 앱 잠금, 인증서 핀 등).
2. `docs/TEST_CHECKLIST.md`로 실기기 테스트(릴리스 빌드) → 실패 항목 수정 → TROUBLESHOOTING 기록.
3. `docs/BACKLOG.md` P0 항목(Galaxy 자동 차단 안내, 웹툰 스트립 처리)부터 착수. 그 다음 P1.

- [x] 개선 백로그 검토·정리 (`docs/BACKLOG.md`), 실기기 테스트 체크리스트 (`docs/TEST_CHECKLIST.md`)
- [x] 구조 개편(조기 교체): Room 기록 저장소(`serverId`+`arcid`), Coil 3, 타입 안전 라우트, ViewModel 의존성 축소, 리더 파일 분리 — DESIGN §3/§9, TROUBLESHOOTING §E
- [x] 구조 개편 커밋의 CI/Security Scan 통과 확인 (run 37589754882 / 37589754810, 첫 시도에 전부 성공)

## 검증 이력
| 날짜 | 무엇을 | 결과 |
|---|---|---|
| 2026-10-07 | 초기 코드 작성 (로컬 빌드 불가) | CI 대기 |
| 2026-10-07 | CI run 37568970519 (커밋 96b5e8a) | ✅ 테스트·린트·디버그 APK 성공 |
| 2026-12-16 | v0.1.11 후보: f4de6f0 (CI 49912530209 / Security 49912530240) | ✅ |
| 2026-12-16 | 2b105ab CI 49913697613 | ❌ 테스트 1건 CME(§K-4) → 22678ff CI 49914367000 / Security 49914367084 ✅ |
| 2026-12-16 | 9e2fbd7 CI 49915723832 | ❌ `InvalidTestClassError`(§K-5) → f0f571f CI 49916543934 / Security 49916543659 ✅ (단위 테스트 117개, Lint 통과) |
| 2026-10-07 | Security Scan run 37568970490 | CodeQL/Lint/gitleaks/mobsfscan ✅, Trivy ❌(빌드 도구 netty 오탐 → C-3로 수정) |
| 2026-10-07 | CI run 37569641719 + Security Scan run 37569641741 (커밋 a4412e2) | ✅ 전부 성공 |
| 2026-10-07 | CI run 37570391069 + Security Scan run 37570391094 (커밋 53e882a, 태스크 하이재킹 수정 후) | ✅ 전부 성공 |
| 2026-10-07 | CI run 37571175724 + Security Scan run 37571175711 (커밋 0658f85) | ✅ 전부 성공, mobsfscan ERROR 0(로컬 검증), Lint 0 errors/19 warnings → C-9로 정리 |
| 2026-10-07 | CI run 37589754882 + Security Scan run 37589754810 (커밋 15b4031, 구조 개편: Room/Coil 3/타입 안전 라우트) | ✅ 전부 성공 |
| 2026-10-07 | 로컬 PC 첫 빌드 (`.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug`, Windows 11/JDK 17) | ✅ 23 tests 통과, app-debug.apk 생성 — §F-1~F-3 해결 후 |
| 2026-10-07 | CI run 37615134952 + Security Scan run 37615134928 (커밋 ce74b24, 로컬 환경 정리·LrrApiTest 호스트 수정·Room 스키마 커밋) | ✅ 전부 성공 |
| 2026-10-07 | Release run 37617782057 (태그 v0.1.0 push) | ❌ Secrets 미완(비밀번호 2개) → 사용자 등록 |
| 2026-10-07 | Release run 37618539572 (workflow_dispatch, main ff 후) | ❌ 서명 빌드·Trivy 통과, `Verify APK signature`의 v2 grep 오탐 → C-10으로 수정 |
| 2026-10-07 | Release run 37619492446 (workflow_dispatch, 커밋 7b372f5의 워크플로로 태그 v0.1.0 빌드) | ✅ 서명 APK·SHA256SUMS·SIGNING-CERT·idsig·mapping 게시 |
| 2026-10-07 | 로컬 빌드 v0.1.1 작업분 (`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`) | ✅ 39 tests, Lint 0 errors/13 warnings(버전 핀), app-debug.apk |
| 2026-10-07 | CI run 37625351034 + Security Scan run 37625350998 (커밋 ae5aa53, v0.1.1 작업분) | ✅ 전부 성공 |
| 2026-10-07 | Release run 37626031611 (태그 v0.1.1) | ✅ lrr-viewer-v0.1.1.apk · SHA256SUMS · SIGNING-CERT · idsig · mapping 게시 → 앱 내 업데이트로 설치 가능 |
| 2026-10-08 | CI run 37711786273 + Security Scan run 37711786278 (커밋 fee68b5, v0.1.2 작업분) | ✅ 전부 성공 |
| 2026-10-08 | Release run 37748445551 (태그 v0.1.2) | ✅ lrr-viewer-v0.1.2.apk · SHA256SUMS · SIGNING-CERT · idsig · mapping 게시 |
| 2026-10-16 | Security Scan run 38904416715 + CI run 38904416607 (커밋 c129813, v0.1.3 작업분) | ✅ 전부 성공 |
| 2026-10-16 | Release run 38905048413 (태그 v0.1.3) | ✅ lrr-viewer-v0.1.3.apk · SHA256SUMS · SIGNING-CERT · idsig · mapping 게시 |
| 2026-10-17 | CI run 38954107928 + Security Scan run 38954108084 (커밋 59b6c30, v0.1.4 작업분) | ✅ 전부 성공 |
| 2026-10-17 | Release run 38954561711 (태그 v0.1.4) | ✅ lrr-viewer-v0.1.4.apk · SHA256SUMS · SIGNING-CERT · idsig · mapping 게시 |
| 2026-10-18 | CI run 39117051180 + Security Scan run 39117051199 (커밋 4b6210b, v0.1.5 작업분) | ✅ 전부 성공 |
| 2026-10-18 | Release run 39117277074 (태그 v0.1.5) | ✅ lrr-viewer-v0.1.5.apk · SHA256SUMS · SIGNING-CERT · idsig · mapping 게시 |
| 2026-10-18 | CI run 39130473158 + Security Scan run 39130473171 (커밋 99ea56c, v0.1.6 작업분) | ✅ 전부 성공 |
| 2026-10-18 | Release run 39130863433 (태그 v0.1.6) | ✅ lrr-viewer-v0.1.6.apk · SHA256SUMS · SIGNING-CERT · idsig · mapping 게시 |
| 2026-10-22 | 로컬 v0.1.7 (`testDebugUnitTest lintDebug assembleDebug`) | ✅ 70 tests, Lint 0 errors — Synology 자리표시 파일로 한 번 실패(§F-6) 후 재실행 |
| 2026-10-22 | CI run 39692041501 + Security Scan run 39692041672 (커밋 1f9a66c, v0.1.7) | ✅ 전부 성공 |
| 2026-10-22 | Release run 39692496754 (태그 v0.1.7) | ✅ lrr-viewer-v0.1.7.apk · SHA256SUMS · SIGNING-CERT · idsig · mapping 게시 |
| 2026-10-22 | 새 위치 `C:\dev\lanraragi-app` 첫 빌드 (`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`, Git Bash `./gradlew help`) | ✅ 70 tests, Lint 0 errors, 자리표시 파일 0개 |
| 2026-11-04 | 에뮬레이터(2560×1600·1080×2340, API 34) + v0.1.7 릴리스 APK + 모의 서버 | ❌ 두 크기 모두 리더를 열면 NPE로 종료, `mapping-v0.1.7.txt`로 `ReaderViewModel.kt:89` 확인(§I-1) |
| 2026-11-04 | `ReaderViewModelInitTest`를 수정 전 코드에 실행 | ✅ 의도대로 실패(같은 NPE, 2/2) → 수정 후 통과 |
| 2026-11-04 | 로컬 v0.1.8 (`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`) | ✅ 72 tests, Lint 0 errors/13 warnings(버전 핀) |
| 2026-11-04 | 에뮬레이터(2560×1600, API 34) + 수정본 R8 릴리스 APK + 모의 서버 | ✅ 리더 열림, 양면에서 6번 넘겨도 크래시 없음 |
| 2026-11-04 | CI run 41782434154·41782434024 + Security Scan run 41782434098·41782434010 (커밋 0821e25, v0.1.8) | ✅ 전부 성공 |
| 2026-11-04 | Release run 41783026673 (태그 v0.1.8) | ✅ lrr-viewer-v0.1.8.apk · SHA256SUMS · SIGNING-CERT · idsig · mapping 게시 |
| 2026-11-04 | 에뮬레이터 + v0.1.8 코드(telephoto 0.16.0) + 경합 조건 모의 서버 | ❌ 크래시 재현: 태블릿 가로 4/11 라운드, 폰 세로 1/8 (§I-2). 읽기 방향 → 세로 넘김 전환 크래시(§I-4), `LOW_MEMORY` 종료(§I-5)도 재현 |
| 2026-11-04 | 같은 조건 + 수정본(`SingleFlightInterceptor` + telephoto 0.19.0) | ✅ 0/12 라운드, 중복 다운로드 487건 중 0건 (§I-2) |
| 2026-12-03 | 에뮬레이터(새 AVD `lrr-tablet` 2560×1600·키보드 없음, API 34) + v0.1.9 R8 릴리스 APK + 모의 서버(39300) — `scripts/smoke` 전체 13묶음(폰 크기 1080×2340 포함) | 242/245. 실패 3건: 리더에서 돌아온 상세 화면 진행률 미갱신(앱 결함 §I-14), 웹툰 "다시 시도" 0개·폰 크기 회전 2→4(시험 스크립트 가정 오류, 앱 정상 §F-7). 일부러 낸 네이티브 종료(`native_exit`) 말고는 크래시 버퍼 비어 있고 프로세스 생존, 경합 조건 0/10 라운드 |
| 2026-12-03 | 로컬 v0.1.9 + §I-14 수정 (`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleRelease "-PappVersionName=0.1.9"`) | ✅ 84 tests, Lint 0 errors/14 warnings(버전 핀) |
| 2026-12-03 | 수정본 APK로 영향 묶음 재실행(앱 데이터 지우고: setup, double_esc·closing_wheel·mouse_back, corrupt·webtoon_retry, keys·rotate, overview·next_archive·search·sheet, phone) | 131/132. §I-14 수정 확인(8쪽에서 닫으면 상세 "8 / 30"), 고친 웹툰 재시도·회전 시험 통과. 실패 1건은 원래 있던 결함 §I-15(웹툰 End가 크기 모르는 마지막 쪽에 못 닿음, 다음 버전) |
| 2026-12-03 | CI run 47047876303·47047876150 + Security Scan run 47047876247·47047876173 (커밋 d86dafe, v0.1.9 + 아이콘) | ✅ 전부 성공 |
| 2026-12-03 | Release run 47048666895 (태그 v0.1.9) | ✅ lrr-viewer-v0.1.9.apk · SHA256SUMS · SIGNING-CERT · idsig · mapping 게시 |
| 2026-12-03 | 로컬 v0.1.10 (`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleRelease "-PappVersionName=0.1.10"`) | ✅ 84 tests, Lint 0 errors/14 warnings(버전 핀), versionCode 1010 |
| 2026-12-03 | 에뮬레이터 폰 크기(1080×2340), 매번 앱을 지우고 새로 설치 + `webtoon` 시나리오, v0.1.9 대 v0.1.10 각 2회 | v0.1.9 ❌ 2/2 "5 / 6"에서 멈춤(§I-15 재현) → v0.1.10 ✅ 2/2 "6 / 6" |
| 2026-12-03 | v0.1.10 태블릿 크기 `webtoon`·`webtoon_retry`·`overview`·`keys` | ✅ 36/36 |
| 2026-12-03 | CI run 47052287611·47052287645 + Security Scan run 47052287624·47052287675 (커밋 b9fe1dc, v0.1.10) | ✅ 전부 성공 |
| 2026-12-03 | Release run 47053002433 (태그 v0.1.10) | ✅ lrr-viewer-v0.1.10.apk · SHA256SUMS · SIGNING-CERT · idsig · mapping 게시 |
| 2026-12-23 | 묶음 R: Security Scan 51456613704 + CI 51456613603(커밋 d756ea6) | ✅ 전부 성공, SARIF 업로드 정상. 숨어 있던 mobsfscan ERROR 1건이 경고로 드러남(오탐, §L-3) |
| 2026-12-23 | Release 모의 실행 51456611380 (`dry_run`, 커밋 d756ea6) | 1차 ❌ `LibraryViewModelTest` 간헐 실패(BACKLOG P2-5) → 재실행 ✅ 임시 키 서명·v3·인증서 일치·패키지 검증 통과, `publish` 건너뜀 |
| 2026-12-23 | 묶음 A0: CI 51461155929 + Security Scan 51461155962(커밋 c753cb7) | ✅ |
| 2026-12-23 | 묶음 A1~A3: CI 51462456769 + Security Scan 51462456754(커밋 8a6f888) | ✅ |
| 2026-12-23 | 묶음 A4·A5: CI 51463582675 + Security Scan 51463582681(커밋 7b15367) | CI ✅(단위 테스트 169개). Security ❌ CodeQL만 — Gradle이 KSP 플러그인을 내려받지 못함(같은 커밋의 CI는 받음, 코드와 무관) → 다음 커밋에서 재확인 |
| 2026-12-23 | 묶음 A 문서: CI 51464975462 + Security Scan 51464975480(커밋 ec3b021) | ✅ |
| 2026-12-24 | 묶음 B2: CI 51500504289 + Security Scan 51500504373(커밋 2dd72a2) | ✅ |
| 2026-12-24 | 묶음 B3: CI 51501484510 + Security Scan 51501484534(커밋 f7c3619) | CI ❌ KSP 플러그인을 내려받지 못함(코드와 무관, 같은 커밋의 Security Scan은 받음), Security ✅ |
| 2026-12-24 | 묶음 B4: CI 51502492501(커밋 aa29ddd) · 51503521624(커밋 92f7370), Security Scan 51502492626 · 51503521592 | CI ❌ 테스트 코드 2건(`in`을 `ConcurrentHashMap`에 씀 §M-8, 완독 표시가 시트를 닫게 된 뒤의 옛 가정) → 다음 커밋에서 수정, Security ✅ |
