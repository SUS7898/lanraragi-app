# 묶음 A 구현 지시서 (v0.1.11에 넣고 태그)

상태: **구현됨(v0.1.11 후보, 커밋 c753cb7·fbfb8c3·1b94bab·8a6f888·821844d·7b15367)** (2026-12-23, 설계 세션 · 사용자 승인됨 · 실기기/실서버 미확인) — 근거는 `2026-12-review-v0.1.11.md`. 이 문서가 아래 세 설계 문서의 해당 부분을 **대체**한다:
`2026-12-continue-reading-long-press.md`(길게 누르기 규칙), `2026-12-library-back-stack.md`(push 규칙), `2026-12-server-scan.md`(기본 동작·판정·진입점).
구현자는 항목별로 커밋을 나눈다(A1~A5). 지시가 실제 코드와 맞지 않으면 이 문서를 먼저 고치고("변경 이유" 한 줄) 구현한다.

## A1. 길게 누르기 = "탭의 반대"
| 위치 | 탭 | 길게 누르기 | ⋮ 버튼 |
|---|---|---|---|
| 서재 카드/목록 행 | 상세 | 빠른 메뉴(기존) | 없음 |
| 이어 읽기 줄 항목 | 이어 읽기 | **상세 화면 직행** | 썸네일 오른쪽 위 작은 ⋮ → 빠른 메뉴(진행률 맥락) |
| 기록 탭 항목 | 이어 읽기 | **상세 화면 직행** | 끝의 ✕를 ⋮로 교체 → 빠른 메뉴("기록에서 삭제" 포함, 스낵바 안내) |
- 힌트 문구: 이어 읽기 줄 `탭: 이어 읽기 · 길게: 상세`, 기록 탭 `탭: 이어 읽기 · 길게: 상세 · ⋮: 메뉴`.
- `ArchiveQuickSheet`: `rememberModalBottomSheetState(skipPartiallyExpanded = true)`. 행 순서를 **제목/진행률 헤더 → 상세 → (나머지 기존 순서)** 로. 메타데이터가 늦게 와도 "상세"의 위치가 움직이지 않게(로딩 중 자리표시 높이 고정 또는 상세를 헤더 바로 아래 고정).
- ⋮의 터치 영역 48dp, `contentDescription = "메뉴"`. 길게 누르기와 ⋮가 서로의 제스처를 먹지 않게(⋮는 별도 `IconButton`, 항목의 `combinedClickable` 밖에 겹쳐 배치).
- 테스트: 컨트롤러 테스트는 그대로 통과. 새 UI 분기는 JVM으로 못 잡으므로 `TEST_CHECKLIST §9k`에 항목 추가.

## A2. 서재 보기 스택 확장
1. `LibraryViewModel.isNavigational(old, new)`: filter, category **+ newOnly, untaggedOnly, hideCompleted, minRating, sortBy, order** 가 다르면 true. (목록↔격자, groupTanks 설정 변경은 false.)
2. **원래 조건으로 돌아오면 pop**: `setQuery(new)` 첫머리에서 `backStack.lastOrNull()?.query == new`이면 push 대신 `goBack()`과 같은 복원(칩 해제, '전체' 카테고리, 즐겨찾기 해제, 검색 ✕가 모두 원래 자리로).
3. **미제출 검색 글자**: `searchText != query.filter`인 상태에서 뒤로 가기 → 글자만 `query.filter`로 되돌리고 포커스 해제, **재조회·pop 없음**(이 처리가 pop보다 먼저). ✕(clearSearch)는 `query.filter`가 비어 있으면 글자만 지우고 재조회하지 않는다.
   `hasActiveFilters`(재조회 판단)에는 제출된 쿼리만 쓰고, 뒤로 가기 가로채기 조건에는 `searchText != query.filter`를 따로 OR.
4. **정렬 유지**: `clearAll()`은 `sortBy/order`를 보존. 정렬은 기기별 설정으로 저장(`AppSettings.librarySortBy`, `libraryOrder`; **SyncedSettings에 넣지 않음** — 기기별 값). 앱 시작 시 이 값으로 초기 쿼리 구성. `SettingsRepository` 키 추가.
   변경 이유(구현): ✕로 ②에 걸리지 않으면(검색 뒤 정렬을 바꾼 경우 등) 일반 규칙대로 push한다 — "어느 것을 바꿔도 직전 자리로"를 지키려면 예외가 없어야 한다.
   다른 화면에서 온 요청(태그 검색·신규 보기)은 ②를 적용하지 않고 항상 새로 조회한다 — 방금 스캔한 작품이 옛 목록에 가려지거나, 뒤로 가기가 출발한 상세를 잃는다.
5. **새 보기는 맨 위에서**: push로 만든 새 쿼리의 첫 페이지가 도착한 시점에 맨 위 스크롤을 한 번 더 요청한다(옛 목록의 key를 따라가 중간에서 시작하는 것 방지).
   변경 이유(구현): 별도 `scrollToTopToken` 대신 이미 소비 처리(`scrollRestored`)가 있는 `restoreToken`/`pendingScroll`을 다시 쓴다 — 소비되지 않는 토큰은 탭을 오갈 때마다 맨 위로 튄다.
6. **상세의 태그 탭 → 뒤로 = 보던 상세**: `LibraryRequest.Search(text, originArchiveId: String? = null)`. push되는 `LibraryView`에 `originArchiveId` 저장. `goBack()`이 그 보기를 pop하면 서재 자리를 복원한 뒤 일회성 이벤트 `reopenArchive(id)`를 내보내고 화면이 `onOpenArchive(id)` 호출(상세의 스크롤은 맨 위여도 됨). ②의 복원(✕ 등)은 상세를 열지 않는다.
   함께(F9): 다른 화면에서 온 태그 검색은 category·newOnly·untaggedOnly·hideCompleted·minRating을 초기화하고 정렬만 유지(`NewOnly`와 같은 방식, 이전 보기는 push되어 있으므로 안전).
7. **프로세스 종료 대비(최소)**: 현재 `query`와 `searchText`를 `SavedStateHandle`에 저장·복원(`viewModel { LibraryViewModel(..., createSavedStateHandle()) }`). 스택과 2페이지 이후 스크롤 복원은 하지 않는다(알려진 한계로 문서화).
8. 서버 주소/키 변경 시: 스택 비움(기존) + 쿼리의 category/filter 초기화 + 맨 위.
- 테스트(`LibraryViewModelTest`): `isNavigational` 표 갱신(칩·평점·정렬 true), 칩 켜기→끄기가 원래 항목·스크롤로 복귀(네트워크 0), 카테고리→'전체' 복귀, 미제출 글자 뒤로(요청 수 불변), `clearAll` 후 정렬 유지, origin 있는 검색 pop → `reopenArchive` 1회, SavedStateHandle 복원, 외부 태그 검색이 필터 초기화+정렬 유지.

## A3. 진행률 되감기
- **F1** `ReaderViewModel`: 첫 로드에서만 `requestedPage`를 쓴다. 이미 한 번 로드된 뒤의 `load()`(새로고침 버튼, 재시도)는 **현재 쪽**에서 시작. 현재 쪽을 `SavedStateHandle`의 `reader_current_page`에 반영하고, 프로세스 복원으로 다시 만들어지면 저장된 쪽이 `requestedPage`보다 우선. (속성은 전부 `init` 위에 — §I-1.)
  변경 이유: 처음 지시한 키 `"page"`가 틀렸다 — `ReaderRoute(id, page)`의 인자가 같은 이름으로 핸들에 이미 들어 있어 `-1`을 복원된 쪽으로 읽는다(TROUBLESHOOTING §K-12).
- **F2** 이어 읽기 줄·기록 탭의 열기: 미완독이면 `onOpenReader(arcid, -1)`(리더가 로컬·서버 중 큰 값 선택), 완독이면 0(기존). 빠른 메뉴의 "처음부터 읽기"는 0 유지.
  결정(출시 전 검토): `-1`인데 로컬은 미완독, 서버만 완독이면 **마지막 쪽**에서 연다(0에서 시작하면 서버 완독이 1로 내려간다). 0부터 다시 읽는 것은 로컬이 완독이거나 로컬 기록이 없고 서버가 완독일 때만.
- 테스트: 새로고침 후 시작 쪽 = 현재 쪽이고 서버 `PUT progress`가 옛 쪽으로 나가지 않음, SavedStateHandle 복원, `-1`일 때 서버 진행률이 더 크면 그 쪽에서 시작. `ReaderViewModelInitTest`(생성자 실행) 유지.

## A4. 서재 스캔 요청 개편
**서버 사실**: `POST /api/shinobu/restart` = 감시자 재시작 = filemap에 없는 파일만 등록(차등 스캔). `POST /api/shinobu/rescan` = filemap 삭제 후 전부 다시 확인. 둘 다 응답 `success`가 0일 수 있다(HTTP 200).
1. **상태 통합** (`ServerScanController`): `Scan = Idle | Running(kind: Quick|Full, before: Int?, latest: Int?, changedAtPoll: Int?, polls: Int) | Finished(kind, before: Int?, after: Int?, result: Added(n) | NoneYet | StillRunningMaybe, watcherAlive: Boolean?) | Failed(message) | Unsupported`.
   변경 이유(구현): `Running.accepted`(서버가 요청을 받기 전에는 폴링하지 않음)와 `Finished.newTotal`("전체 NEW N권" 표시용)을 더했고, `before`를 모를 때는 `Added(null)`이다.
   `startScan(kind)`: Running이면 거부. Quick → `shinobuRestart()`, Full → `shinobuRescan()`. 응답 본문을 파싱해 `success == false`면 `Failed`. 기존 `restartWatcher()`/`rescan()` 분리 상태는 제거.
2. **판정**(3초 간격, 폴링한 시간만 계산): 변화 없음 → Quick 20회(60초)/Full 60회(3분) 뒤 `NoneYet`. 첫 변화 뒤 10회(30초) 연속 무변화 → `Added(after-before)`. 총 200회(10분) → `StillRunningMaybe`. `before`를 못 읽었으면 증가분을 표시하지 않는다(`Added` 대신 `after`만). 종료 시 `shinobuStatus()`로 생존 확인.
   종료 후 5분 안에 다시 시작하면 확인 문구에 "앞선 확인이 아직 돌고 있으면 끊깁니다" 추가.
3. **쓰기 가능 조건**: `apiKey.isNotBlank() || (info != null && !info.has_password)` — 컨트롤러와 화면 모두. 불가 시 이유와 "설정 → 서버에서 API 키 입력" 안내.
4. **태깅**: 스캔 `Running` 중 비활성("새 파일 확인이 끝난 뒤 실행하세요"). 메타데이터 PUT이 423이면 새로 읽어 최대 2회 재시도 후 실패 처리.
5. **스캔 화면 문구/배치**: 맨 위 기본 버튼 **"새 파일 찾기"**, 그 아래 보조 "전체 재스캔". 
   설명: "새 파일 찾기는 아직 등록되지 않은 파일만 확인하고, 전체 재스캔은 파일 목록을 지우고 모든 파일을 다시 확인합니다(오래 걸림). 파일 복사가 끝난 뒤 누르세요."
   결과 문구: `지금까지 +N권` / `아직 새 작품이 없습니다. 서버에서 계속 확인 중일 수 있습니다` / 감시자 멈춤이면 "멈춤 — '새 파일 찾기'가 다시 시작합니다". "NEW N권"은 "전체 NEW N권". 한 줄 안내: "NAS에서 지운 파일은 스캔으로 목록에서 사라지지 않습니다."
   틀린 기존 문구("재스캔은 하지 않습니다", "디스크를 한 번 모두 읽음", "모두 서버 설정을 바꾸므로") 삭제.
6. **서재 진입점**: `LibraryScreen` 필터 줄 끝에 `AssistChip("새 파일 찾기")`. 탭 → 확인 다이얼로그(위 설명 첫 문장 + 실행) → `startScan(Quick)`. 쓰기 불가면 다이얼로그 대신 스캔 화면으로 이동(거기서 이유 안내). 당겨서 새로고침에는 연결하지 않는다.
7. **서재 배너**(필터 줄 아래 한 줄, 스캔 상태가 Idle이 아니고 사용자가 닫지 않았을 때): Running `새 파일 확인 중 · +N권` + [자세히 → 스캔 화면]; Finished(Added) `새 작품 +N권` + [보기 → `LibraryRequest.NewOnly`] + ✕; NoneYet/StillRunningMaybe 문구 + ✕; Failed 문구 + [자세히] + ✕(변경 이유: ✕가 없으면 다음 스캔까지 닫을 수 없다). 완료 시 스낵바 1회(§K-6의 consume 규칙: `finally`에서 id 일치 시 소비).
8. **자동 새로고침**: Running 중 `latest`가 증가했고 서재가 맨 위(`firstVisibleItemIndex == 0`)·필터 없음·스택 비어 있음이면 `vm.refresh()`. 아니면 배너만 갱신(자리 튐 금지).
9. **폴링 위치**: 스캔이 Running이면 `HomeScreen`에서도 `repeatOnLifecycle(STARTED)`로 `controller.pollWhileVisible()` 호출. 컨트롤러는 동시에 한 루프만 돌게 보호(두 화면이 불러도 중복 요청 없음).
10. `scripts/smoke/mock_lrr.py`: restart 후 2회 폴링 뒤 +2권, rescan 후 4회 뒤 +3권, `has_password`를 환경변수로 전환 가능, `success:0` 모드. `smoke_scan.py`를 새 화면 구조·서재 칩에 맞게 수정.
- 테스트(`ServerScanControllerTest`): Quick/Full 각각 늦은 첫 증가, 작품 간 긴 공백(중간 완료 금지), 무변화 → NoneYet, `success:0` → Failed, `before` 미확인, Running 중 재시작 거부, 비밀번호 없는 서버에서 키 없이 쓰기 가능, 스캔 중 태깅 거부, 423 재시도 후 성공/실패, 단일 폴링 루프. `LibraryViewModelTest`: 배너 → NewOnly.

## A5. 소소한 정정
- `Models.kt` `tocEntries`: `jsonPrimitive` 접근이 객체/배열에서 예외 → `as? JsonPrimitive`로. 테스트 추가(`{"name":{},"page":[]}`가 무시됨).
- 동기화 파일의 `server` 식별자에서 userinfo(`user:pass@`) 제거(`SyncModel.serverId`), 화면(`SyncSection.kt`)·`SECURITY.md` 문구를 사실대로: "API 키는 넣지 않습니다. 서버를 구분하기 위한 주소(호스트·경로)는 들어갑니다." 기존 파일과의 호환(userinfo 없는 주소는 값이 그대로) 테스트.

## 문서 갱신(각 커밋에서)
`docs/TROUBLESHOOTING.md`(겪은 문제·확인한 사실), `docs/DESIGN.md §5b/§5c`, `docs/BACKLOG.md` 세션 7의 묶음 A 체크, `docs/TEST_CHECKLIST.md §9k`(아래 수용 기준의 수동 항목 + 검토 문서 §4의 실서버 확인 절차 8개), `docs/PROGRESS.md`, 대체된 세 설계 문서 머리에 "→ `2026-12-bundle-a.md`로 일부 대체" 한 줄.

## 수용 기준
- [ ] 이어 읽기·기록: 길게 → 상세, ⋮ → 메뉴(완독/삭제), 탭 → 이어 읽기. 시트는 처음부터 전체 높이, "상세"가 헤더 바로 아래.
- [ ] 칩·평점·정렬·카테고리·검색·태그 어느 것을 바꿔도 뒤로 가기가 직전 자리로(로딩 없음). 칩을 다시 꺼도 원래 자리. 정렬은 재시작 후에도 유지.
- [ ] 상세에서 태그 탭 → 서재 결과 → 뒤로 = 그 상세. 검색창에 치다 만 글자는 뒤로 한 번에 사라지고 목록은 그대로.
- [ ] 리더 새로고침 후 같은 쪽. 다른 기기에서 더 읽은 책을 이어 읽기로 열면 더 읽은 쪽.
- [ ] 서재에서 "새 파일 찾기" → 배너 → +N권 → 보기. 스캔 화면의 기본 버튼도 같은 동작. 키 없는 비밀번호 서버에선 안내, 비밀번호 없는 서버에선 동작.
- [ ] CI·Security Scan 녹색, Lint 0 errors, 새 ViewModel 생성자 테스트, CLAUDE.md 규칙 준수.
