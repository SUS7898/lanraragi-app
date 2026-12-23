# 서재 뒤로 가기: 검색·태그 이동 전 자리로 되돌아오기 (서재 보기 스택)

상태: **구현됨(v0.1.11 후보, 커밋 f4de6f0)** (설계 2026-12-16, 설계 세션 · 구현 같은 날, CI·Security Scan 녹색 — 실기기/에뮬레이터 미확인) · 대상 버전: v0.1.11 후보
→ `2026-12-bundle-a.md`로 일부 대체 (이동으로 보는 조건·✕·정렬 유지·상세로 돌아가기).

## 1. 배경
사용자 보고: "검색이나 태그로 이동 후 뒤로가기를 하면 위치가 초기화되어서 불편함."
코드 확인(`LibraryScreen.kt`, `LibraryViewModel.kt`):
- `BackHandler(enabled = state.hasActiveFilters) { vm.clearAll() }` — 뒤로 가기가 **모든 필터·검색어를 한 번에 지우고** `refresh()`하므로
  목록이 처음부터 다시 로드되고 스크롤은 맨 위로 간다. 검색 전에 300번째 작품을 보고 있었다면 그 자리는 사라진다.
- 태그 탭(상세 → `pendingLibrarySearch` → `searchTag`)도 같은 경로라 "태그 검색 → 뒤로"에서 원래 목록 위치를 잃는다.
- `HomeScreen`은 탭을 `when (tab)`으로 바꾸고 `SaveableStateHolder`를 쓰지 않아, 기록/설정 탭에 갔다 오면 `rememberLazyGridState`가
  초기화된다(같은 증상의 다른 경로). 상세/리더에서 돌아올 때는 NavHost가 `HomeRoute` 항목의 saveable 상태를 복원하므로 괜찮다.

## 2. 검토한 대안
| 안 | 내용 | 판단 |
|---|---|---|
| A. 뒤로 가기 때 `clearAll` 후 이전 스크롤 인덱스만 복원 | 간단 | 목록이 다시 로드되어 복원 인덱스까지 페이지를 여러 번 받아야 함(300번째면 3페이지), 필터 조합도 사라짐 |
| **B. 서재 "보기 스택"** | 검색/태그/카테고리 같은 **이동성 변경**마다 이전 보기(쿼리+검색어+스크롤 위치+받아둔 항목 스냅샷)를 스택에 넣고, 뒤로 가기는 pop해 즉시 복원 | 브라우저 뒤로 가기와 같은 기대와 일치, 네트워크 0 |
| C. 검색을 별도 화면(라우트)으로 | NavHost가 상태를 자동 보존 | 서재 UI 전면 변경, 필터 칩·이어 읽기 줄과 충돌 |

**결정: B.** 스택 깊이 10, 항목 스냅샷은 메모리만(프로세스 재시작 시 비움). 탭 전환 손실은 `SaveableStateHolder`로 별도 수정.

## 3. 동작 규칙
- **push(이동성 변경)**: 검색 제출(`submitSearch`/`useSearch`), 태그 검색(`searchTag`, `pendingLibraryRequest`), 카테고리 선택/해제, 즐겨찾기만 보기 토글,
  신규만 등 필터 요청(`LibraryRequest.Filter`). 변경 **직전**의 보기를 push한다. 같은 쿼리로의 변경은 push하지 않는다.
- **수정(push 없음)**: 정렬 기준/순서, 목록·격자 보기, 서버 페이지 추가 로드, 당겨서 새로고침, 평점 최소값 조절(같은 결과 집합의 조정으로 본다).
  *검토 메모: 평점/신규/미태그/완독 숨김 칩도 "이동"으로 볼 수 있으나, 칩은 바로 되돌릴 수 있어 수정으로 둔다. 실사용 후 바꿀 수 있게 `isNavigational(old, new)` 한 함수에 모은다.*
- **뒤로 가기**: 스택이 비어 있지 않으면 pop → 쿼리·검색어·항목·`filtered/total/endReached`·스크롤(첫 보이는 index+offset)을 복원. 복원 직후 조용히
  백그라운드 `refresh`는 **하지 않는다**(자리 튐 방지). 스택이 비었고 필터가 있으면 기존대로 `clearAll`, 그것도 아니면 앱 종료(기존).
- **스택 초기화**: 서버 주소/키 변경(기존 재조회 경로), 당겨서 새로고침은 스택을 **유지**(현재 보기만 갱신).
- 상세/리더에서 돌아올 때: 기존처럼 유지(별도 처리 없음). 탭 전환: `HomeScreen`에서 `rememberSaveableStateHolder()`로 탭별 UI 상태 보존.
- 스크롤 복원: `LazyGridState.scrollToItem(index, offset)`을 **항목이 복원된 뒤** 한 번(`LaunchedEffect(restoreToken)`). 격자 열 수가 바뀌어도 index 기준이라 근사 복원.

## 4. 데이터 구조 (`LibraryViewModel`)
```
data class LibraryView(
  query: SearchQuery, searchText: String,
  items: List<Archive>, filtered: Int, total: Int, endReached: Boolean,
  firstVisibleIndex: Int, firstVisibleOffset: Int,
)
private val backStack = ArrayDeque<LibraryView>()   // 최대 10, 오래된 것부터 버림
UiState += canGoBack: Boolean, restoreToken: Int, pendingScroll: Pair<Int,Int>?
fun snapshotScroll(index, offset)   // 화면이 스크롤 멈출 때마다(snapshotFlow, distinct) 현재 보기의 스크롤을 갱신
fun goBack(): Boolean               // pop 성공 여부. 실패면 호출자가 clearAll/종료 판단
```
- `setQuery(new)`는 `isNavigational(old, new)`이면 `pushCurrentView()` 후 적용. `searchTag/useSearch/submitSearch`는 `setQuery` 경유라 자동.
- `pendingLibrarySearch`는 서버 스캔 설계의 `pendingLibraryRequest`(sealed)로 통합(그 문서 §5-5와 같은 변경, 한 번만 구현).

## 5. 구현 지시
1. `ui/library/LibraryViewModel.kt`: §4. `clearAll()`은 그대로 두되 `BackHandler`는 `if (!vm.goBack()) vm.clearAll()`.
   `BackHandler(enabled = state.canGoBack || state.hasActiveFilters)`.
2. `ui/library/LibraryScreen.kt`: `snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }` → `vm.snapshotScroll`;
   `LaunchedEffect(state.restoreToken) { state.pendingScroll?.let { gridState.scrollToItem(it.first, it.second); vm.scrollRestored() } }`.
   항목 키가 `arcid`라 복원 시 재구성 비용 작음. 이어 읽기 줄(헤더 item)이 있을 때 index 보정 1.
3. `ui/home/HomeScreen.kt`: `val holder = rememberSaveableStateHolder(); holder.SaveableStateProvider(tab) { when (tab) … }`.
4. 검색창 포커스/IME: pop 시 `searchText`가 복원되면 포커스는 주지 않는다(키보드가 튀어나오지 않게).

## 6. 테스트 (JVM, `LibraryViewModelTest` 확장 — MockWebServer 응답 순서 §F-5 주의)
- (a) 검색 → goBack → 이전 쿼리·항목·filtered·스크롤 복원, 네트워크 호출 없음. (b) 같은 쿼리 재제출은 push 안 함. (c) 정렬 변경은 push 안 함.
- (d) 깊이 10 초과 시 가장 오래된 것 제거. (e) 스택 비었을 때 goBack=false. (f) 태그 검색(`applyRequest(Search)`)도 push.
- (g) `isNavigational` 표 단위 테스트.

## 7. 문서 · 수용 기준
- `docs/DESIGN.md §5b`에 "서재 뒤로 가기 = 보기 스택" 규칙, `docs/BACKLOG.md` 세션 6에 ✅, `docs/TEST_CHECKLIST.md §9k`에:
  - [ ] 서재를 멀리 스크롤 → 검색 → 뒤로: 검색 전 자리(같은 작품이 화면에)로 복귀, 로딩 없음.
  - [ ] 상세의 태그 탭 → 서재 태그 결과 → 뒤로: 검색 전 서재 자리 복귀. 한 번 더 뒤로: 필터 없으면 종료 확인 흐름(기존).
  - [ ] 카테고리 선택 → 뒤로 → 이전 카테고리/전체로 복귀. 정렬 변경 후 뒤로는 정렬을 되돌리지 않고 이전 보기로 간다(규칙대로).
  - [ ] 기록 탭 갔다가 서재 탭 복귀: 스크롤 유지.

## 8. 구현 메모 (구현 에이전트, 2026-12-16)
설계와 달라진 점 — 모두 같은 커밋에서 반영:
- `LibraryView`에 `skipped`, `nextStart`, `complete` 추가. 변경 이유: 복원 뒤 `loadMore`가 올바른 서버 오프셋에서 이어 받아야 하고(§S-6),
  로딩 중/오류 상태에서 떠난 보기는 항목이 쿼리와 맞지 않을 수 있어 복원 직후 한 번 `refresh`한다(완전한 보기는 §3대로 refresh 없음).
- push 시 새 보기는 **맨 위**에서 시작(`pendingScroll = -1 to 0`, -1 = 헤더 위). 변경 이유: 그대로 두면 격자가 옛 인덱스를 유지해 새 결과의 중간이 보인다.
- 스크롤 인덱스는 헤더(이어 읽기 줄)를 뺀 값으로 저장, -1은 헤더. 복원 때 현재 헤더 유무로 다시 더한다(§5-2의 "index 보정 1").
- 검색창 ✕(`clearSearch`)와 `clearAll`은 push하지 않는다(`setQuery(push = false)`). 변경 이유: ✕ 뒤 뒤로 가기가 방금 지운 검색으로 되돌아가면 어색하고,
  스택에 남은 이전 보기(검색 전 자리)로 가는 편이 기대와 맞다.
- `pendingLibraryRequest`(sealed `LibraryRequest`)는 이 커밋에서 `Search`만으로 도입하고, `Filter(newOnly)`는 서버 스캔 커밋에서 추가한다.
- `ArrayDeque.removeFirst()` 대신 `removeAt(0)`(compileSdk 35에서 `List.removeFirst` NewApi 린트 회피, TROUBLESHOOTING §K-1).

### 8a. 검토 반영 (2026-12-16)
- 메모리: 저장하는 보기는 항목을 `첫 보이는 index + 200`까지만 남긴다(평점 필터 보기는 한 번에 전체를 받으므로 제외). 잘린 보기는 `nextStart = 남긴 수`,
  `endReached = false`라 복원 뒤 스크롤하면 `loadMore`가 이어 받는다(남긴 수는 원본 오프셋의 하한, 겹친 항목은 arcid로 제거).
- 빠른 메뉴로 바꾼 별점·NEW는 저장된 보기의 항목에도 반영(뒤로 가기로 옛 배지가 돌아오지 않음).
- 헤더 보정: 기록을 `AppGraph.recentHistory`(앱 수명 `stateIn`, 처음엔 null)로 읽어 탭 전환·복귀 첫 프레임부터 이어 읽기 줄이 있다. 기록이 아직 null이면
  스크롤 저장·복원을 하지 않는다(헤더 유무를 모르는 상태에서 1칸 어긋나는 것 방지).
