# 이어 읽기 줄 · 기록 항목 길게 누르기 → 빠른 메뉴(상세 포함)

상태: **구현됨(v0.1.11 후보, 커밋 2b105ab, 수정 22678ff)** (설계 2026-12-16, 설계 세션 · 구현 같은 날, CI·Security Scan 녹색 — 실기기/에뮬레이터 미확인) · 대상 버전: v0.1.11 후보
→ `2026-12-bundle-a.md`로 일부 대체 (길게 누르기 규칙·시트 행 순서).

## 1. 배경
- 서재 상단 "이어 읽기" 줄(`LibraryScreen.ContinueReadingRow`)은 탭 = 이어 읽기뿐이다. 항목을 자세히 보거나 줄에서 치우려면
  서재에서 다시 찾아야 한다. 사용자 제안: "길게 눌렀을 때 상세 보기".
- 서재 카드/목록 행은 이미 길게 누르기 → `ArchiveQuickSheet`(별점·즐겨찾기·NEW·처음부터 읽기·**상세**)이고,
  기록 탭(`HistoryScreen`)은 길게 누르기 → 상세 화면으로 바로 간다. 즉 같은 제스처가 화면마다 다르게 동작한다.

## 2. 검토한 대안
| 안 | 장점 | 단점 |
|---|---|---|
| A. 길게 누르기 → 상세 화면 직행 (사용자 제안, 기록 탭과 동일) | 구현 최소, 예측 가능 | 가장 잦은 욕구인 "줄에서 치우기(완독·삭제)"는 여전히 두 화면 이동 |
| B. 길게 누르기 → 기존 `ArchiveQuickSheet` (서재 카드와 동일) | 제스처 일관성, 상세는 시트 안 한 탭 | 시트가 `Archive`(서버 메타데이터)를 요구 → 기록 항목은 받아와야 함 |
| **C. B + 진행률 맥락 동작 추가** | 상세·별점·즐겨찾기에 더해 **완독으로 표시 / 기록에서 삭제**로 줄 정리가 제자리에서 끝남. 기록 탭도 같은 시트로 통일 | 메타데이터 조회 1회(캐시됨), 시트에 조건부 행 2개 |
| D. 상세 화면에 "기록 삭제" 추가만 | 간단 | 제스처 불일치 그대로 |

**결정: C.** "상세 보기"는 시트의 기존 "상세" 행으로 충족되고(사용자 제안 포함), 같은 제스처가 서재·이어 읽기·기록에서 같은
시트를 연다. 서버에서 지워진 작품(메타데이터 404)도 기록에서 치울 수 있어야 하므로 **축소 시트**를 둔다.

## 3. UX 흐름
1. 이어 읽기 항목 / 기록 항목을 **길게 누르기**(햅틱 `LongPress`) → 시트가 즉시 열리며 상단에 제목·`N / M 페이지`·마지막 읽음 시각.
   - 서재 목록에 이미 있는 작품이면 바로 완전한 시트. 아니면 `GET /api/archives/{id}/metadata`를 받는 동안 상단 정보 + 진행 표시,
     도착하면 별점·즐겨찾기·NEW 행이 채워진다(시트가 닫히거나 깜빡이지 않음).
   - 조회 실패(404 등): **축소 시트** — 제목(기록의 title), 오류 한 줄("서버에서 찾을 수 없음"), 행: `기록에서 삭제`, `다시 시도`, `상세`(상세 화면이 자체 오류를 보여줌).
2. 시트 행 (위→아래): 별점 · 즐겨찾기 · NEW 토글 · **완독으로 표시**(진행률 맥락일 때만) · 처음부터 읽기 · **기록에서 삭제**(진행률 맥락일 때만) · 상세.
   - 완독으로 표시: 로컬 진행률을 마지막 쪽으로(`page = pageCount-1`, `pageCount`를 모르면 메타데이터의 `pagecount`),
     설정 "서버에 진행률 저장"이 켜져 있고 서버가 추적하면 `PUT /api/archives/{id}/progress/{pagecount}`. 줄에서 즉시 사라진다(isCompleted).
     되돌리기: 스낵바 "완독으로 표시함 · 실행 취소"(이전 page로 복원). 서버 진행률은 되돌리지 않는다(앱의 기존 원칙: 서버 진행률은 전진만).
   - 기록에서 삭제: `ReadingProgressRepository.remove` (툼스톤 포함, 기록 탭 X 버튼과 동일 경로). 스낵바 "기록에서 삭제함"(실행 취소 없음 — 툼스톤 때문. 대신 확인 없이 1탭으로 두되 되돌리기는 "다시 읽기 시작"으로 자연 복구).
3. 이어 읽기 줄 제목 오른쪽에 힌트 `탭: 이어 읽기 · 길게: 메뉴`(labelSmall, onSurfaceVariant). 기록 탭의 기존 힌트 문구를 `길게 누르기: 메뉴`로 수정.
4. 기록 탭 길게 누르기도 같은 시트(상세 직행 → 시트). X 버튼은 그대로 둔다.

## 4. 데이터 · API
- 추가 API 호출 없음(기존 `metadata`, `setRating`, `favorites.toggle`, `clearNew/setNew`, `updateProgress`).
- `ReadingProgressRepository`에 `markCompleted(arcid, pageCountHint: Int?): ReadingProgress?`(이전 값을 반환해 실행 취소에 사용),
  `restore(previous: ReadingProgress)`(정확히 이전 행으로 되돌림, `lastReadAt`은 now). 동기화 병합(`putIfNewer`, lastReadAt 기준)과 충돌 없음.
- 시트 상태를 한 곳에서: `ui/library/ArchiveQuickController`(또는 동등한 이름) — 입력 `arcid`, 선택적 `knownArchive`, 선택적 `progress`;
  상태 `QuickState(arcid, archive?, progress?, loading, error, busy)`; 동작 `rate/toggleFavorite/toggleNew/markCompleted/removeProgress/retry`.
  `LibraryViewModel`은 기존 `setRating/toggleNew/toggleFavorite`를 이 컨트롤러로 위임하거나 공유한다. `HistoryScreen`은 작은 `HistoryViewModel`
  (deps: api, progress, favorites, settings)로 같은 컨트롤러를 쓴다. (현재 HistoryScreen은 VM이 없음.)
- 메타데이터 조회 결과는 컨트롤러 내부 `Map<arcid, Archive>`(LRU 50)로 캐시. 서재 목록에 있는 작품은 조회하지 않는다.

## 5. 구현 지시 (파일 단위)
1. `ui/library/ArchiveQuickSheet.kt`: 파라미터 추가 `progress: ReadingProgress? = null`, `loading: Boolean = false`, `error: String? = null`,
   `onMarkCompleted: (() -> Unit)? = null`, `onRemoveProgress: (() -> Unit)? = null`, `onRetry: (() -> Unit)? = null`. `archive`는 nullable로
   (축소 시트). 상단 헤더에 진행률 줄. 행의 노출 조건은 §3.
2. `ui/library/ArchiveQuickController.kt`(신규): §4. 코루틴 `catch (e: Exception)`은 `CancellationException` 먼저 재던지기(CLAUDE 규칙).
3. `ui/library/LibraryViewModel.kt`: `quickArchiveId` 로직을 컨트롤러로 이전. `openQuick(arcid, progress?)`, `closeQuick()`.
4. `ui/library/LibraryScreen.kt`: `ContinueReadingRow`에 `onLongPress: (ReadingProgress) -> Unit` + `combinedClickable` + 햅틱, 힌트 문구.
   카드/목록 행의 길게 누르기도 `vm.openQuick(archive.arcid)`로 통일.
5. `ui/history/HistoryViewModel.kt`(신규) + `HistoryScreen.kt`: 길게 누르기 → 시트. 힌트 문구 수정.
6. `data/ReadingProgressRepository.kt`: `markCompleted`, `restore`. `db/AppDatabase.kt` 변경 없음(스키마 그대로, 버전 유지).
7. `AppGraph.kt`: 필요 시 `historyDeps` 또는 생성자 인자 제공(ViewModel은 필요한 의존성만 받는 기존 원칙).

## 6. 테스트 (JVM)
- `ArchiveQuickControllerTest`: (a) 서재에 있는 작품은 네트워크 호출 없이 즉시 열림, (b) 없는 작품은 `metadata` 1회 호출 후 채워짐,
  (c) 404면 축소 상태(error 설정, archive null), (d) 재시도, (e) `markCompleted`가 서버 추적 켜짐/꺼짐에 따라 `PUT progress` 호출 여부.
  MockWebServer 사용(기존 `LrrApiTest` 패턴, §F-3·§F-5 함정 참고).
- `ReadingProgressRepositoryTest`가 없으면 DAO 가짜(인메모리 Map)로 `markCompleted/restore` 검증.
- 기존 `LibraryViewModelTest` 통과 유지. ViewModel 생성자 실행 테스트(§I-1 규칙) — `HistoryViewModel`에도 둔다.

## 7. 문서 갱신 (같은 커밋)
- `docs/BACKLOG.md`: S-12 아래에 "이어 읽기·기록 길게 누르기 통일" 항목 ✅ 표기(이 문서 링크).
- `docs/TEST_CHECKLIST.md`: `## 9k. v0.1.11 추가` 절에 §8 수용 기준의 수동 확인 항목.
- `docs/PROGRESS.md`: v0.1.11 후보 항목(미릴리스) 추가. `docs/DESIGN.md §5b`: 길게 누르기 규칙 한 줄("아카이브를 길게 누르면 어디서나 같은 빠른 메뉴").
- 겪은 문제는 `docs/TROUBLESHOOTING.md`에.

## 8. 수용 기준
- [ ] 이어 읽기 항목 길게 누르기 → 시트(햅틱), 탭 → 이어 읽기 (기존 동작 유지).
- [ ] 서재 목록에 없는 작품도 1초 내 시트가 채워진다(LAN 기준). 조회 중에도 "기록에서 삭제"·"상세"는 눌린다.
- [ ] 서버에서 지워진 작품: 축소 시트에서 "기록에서 삭제"가 동작한다.
- [ ] 완독으로 표시 → 줄에서 사라짐, 스낵바 실행 취소로 복귀, 서버 추적 켜짐이면 웹 UI 진행률이 마지막 쪽.
- [ ] 기록 탭 길게 누르기도 같은 시트, X 버튼 동작 유지. 서재 카드 시트의 기존 동작 회귀 없음.
- [ ] CI(단위 테스트·Lint 0 errors)·Security Scan 녹색. 새 코드에 `pointerInput(Unit)` 콜백이 있으면 `rememberUpdatedState`.

## 9. 위험 · 보류
- 시트 열림 중 기록이 동기화로 바뀌면 헤더 수치가 갱신된다(StateFlow). 삭제된 뒤 시트가 떠 있으면 닫는다.
- 보류: 길게 누르기 대신 마우스 오른쪽 클릭(Rii) 매핑 — §I-3의 One UI 보조 버튼 문제로 이번엔 제외.

## 10. 구현 메모 (구현 에이전트, 2026-12-16)
- 컨트롤러: `ui/library/ArchiveQuickController.kt`(소유자 `viewModelScope` 위의 순수 클래스). 스낵바는 컨트롤러의 `notice: StateFlow<Notice?>`
  (`undoable`이면 "실행 취소" → `undo()`), 시트+스낵바 연결은 공유 컴포저블 `ArchiveQuickSheetHost`(서재·기록 탭이 같이 씀).
  알림은 스낵바가 끝난 **뒤에** 소비한다 — 먼저 지우면 `LaunchedEffect` 키가 바뀌어 실행 취소 버튼이 바로 사라진다.
- `markCompleted(arcid, pageCountHint)`는 **기존 기록 행**만 바꾼다(진행률 맥락에서만 열리므로). 행이 없거나 페이지 수를 모르면 null(변경 없음).
- 축소 시트 판정: 메타데이터 404 **또는 400**(LANraragi·모의 서버가 없는 arcid에 400을 주기도 함) → "서버에서 찾을 수 없음", 그 밖의 오류는 `userMessage()`.
- 시트가 열린 동안 `progress.recent`를 지켜 헤더를 갱신하고, 행이 지워지면 시트를 닫는다(§9).
- 햅틱: `combinedClickable`이 길게 누르기 햅틱을 스스로 낸다(Compose Foundation 1.8+, 서재 카드와 같은 방식). 따로 `performHapticFeedback`을 부르지 않는다(이중 진동 방지).
- `AppGraph` 변경 없음: `HistoryViewModel`은 화면에서 `graph.api/progress/favorites/settingsState`를 받아 만든다(기존 VM 생성 방식).
- `LibraryViewModel`의 `setRating/toggleNew/toggleFavorite/busyId`는 제거하고 `quick`(컨트롤러)으로 옮겼다. 컨트롤러의 편집 결과는 콜백으로 서재 카드에 반영.

### 10a. 검토 반영 (2026-12-16)
- **서버 진행률은 스낵바가 실행 취소 없이 끝난 뒤에 보낸다.** 전에는 완독 표시와 함께 `PUT progress`를 보내서, 실행 취소 후 리더가 max(로컬, 서버)로
  마지막 쪽에서 열렸다. 지금은 `PendingCompletion`을 들고 있다가 `consumeNotice(id)`에서(실행 취소가 아니면) 보낸다. 앞선 완독 표시의 스낵바가
  새 알림으로 밀려나면 그 시점에 확정한다. 화면(ViewModel)이 통째로 사라지면 서버에는 안 보내질 수 있다(로컬은 완독 상태 유지).
- 알림 소비는 호스트의 `finally`에서 **id가 같을 때만**. 스낵바가 컴포지션을 떠나며 취소돼도 소비되고, 그 뒤의 `undo(id)`는 무시된다(리더에서 그사이 읽은 진행률을 덮어쓰지 않음).
- 컨트롤러의 `runCatching`을 취소를 다시 던지는 `attempt`로 교체.
