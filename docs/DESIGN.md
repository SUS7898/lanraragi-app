# 설계 문서 (DESIGN)

> 결정 사항은 "무엇을 / 왜 / 대안" 형식으로 기록한다. 바꾸면 여기부터 고친다.

## 1. 목표와 범위
- 사용자의 NAS에서 컨테이너로 도는 **LANraragi** 전용 Android 뷰어 (Galaxy 폰/태블릿).
- Mihon + LANraragi 확장에서 일부 아카이브가 `NumberFormatException: For input string: ""`로
  열리지 않는 문제를 근본적으로 피한다.
- Google Play 미배포. 설치 경고 최소화(일관된 릴리스 키 서명, v2/v3), 앱 내 업데이트.
- **스트리밍 열람**: 아카이브 전체 다운로드 없이 페이지 단위로 받아오고, 몇 장 미리 받기.
- CI에 보안 취약점 점검 단계 포함.

## 2. Mihon 오류의 원인 (조사 결과)
keiyoushi `extensions-source` LANraragi 확장 `LANraragi.kt` 277행:
```kotlin
val date = 1000 * (getNSTag(arc.tags, "date_added")?.first()?.toLong() ?: 0)
```
태그가 `date_added:` 처럼 값이 비어 있으면 `"".toLong()` → NumberFormatException.
그 외에도 `pagecount`/`progress`가 `""`나 문자열로 오는 서버/플러그인 조합이 있다.
→ 이 앱은 모든 숫자/불리언을 `LenientXxxSerializer`로 파싱하고, 검색 목록은 항목별로
개별 디코딩해서 **깨진 항목 하나가 목록 전체를 막지 않게** 한다 (`LrrApi.decodeArchives`).
회귀 테스트: `ModelsParsingTest`, `LrrApiTest`.

## 3. 아키텍처 (세션 1 후반 구조 개편 반영)
- 단일 모듈 `:app`, Kotlin 2.1 + Jetpack Compose(Material3), **수동 DI(`AppGraph`)**.
  Hilt/Koin·멀티모듈은 이 규모에서 비용만 늘려 **채택하지 않음**(결정). ViewModel은 `AppGraph` 전체가 아니라
  필요한 의존성만 생성자로 받는다(`LibraryViewModel(api, settings)`, `ReaderViewModel(Deps, …)`) → JVM 테스트 가능.
- 상태: `StateFlow` + `ViewModel`. 설정은 DataStore(Preferences). **읽기 기록/진행률은 Room**(`data/db/AppDatabase.kt`,
  `reading_progress` 테이블, PK `(serverId, arcid)`). JSON 블롭 저장은 폐기(릴리스 전이라 마이그레이션 없음).
- **데이터 식별자**: 모든 로컬 레코드는 `serverId`를 가진다(현재는 상수 `DEFAULT_SERVER_ID`). 서버 프로필 여러 개를
  지원할 때 스키마 변경 없이 `ReadingProgressRepository(dao, serverId)`만 동적으로 바꾸면 된다.
  `readingModeOverride` 컬럼 = 작품별 읽기 방향(바텀바 빠른 전환은 "이 작품만", 설정 시트는 기본값).
- 네트워크: OkHttp 단일 클라이언트. `LrrAuthInterceptor`가 **설정된 서버 호스트에만**
  `Authorization: Bearer base64(apiKey)` 부여(GitHub 등 다른 호스트로 키 유출 방지),
  "평문 HTTP 허용" 설정을 런타임에 강제.
- 이미지: **Coil 3**(`coil3-compose` + `coil-network-okhttp`, API용 OkHttp 클라이언트 공유) + telephoto
  `zoomable-image-coil3`(대형 이미지 서브샘플링/핀치 줌). Coil 3는 기본적으로 HTTP 캐시 헤더를 무시하므로
  별도 설정 없이 LRR 페이지가 디스크 캐시(기본 512MB)에 남는다. Coil 2는 유지보수 모드라 초기에 이전함(결정).
- 미리 받기: 다음 N장(기본 3)을 `DiskOnlyDecoder`(디코딩 안 함)로 enqueue → 비트맵 메모리 낭비 없이 디스크 캐시만 채움.
- **같은 URL은 한 번에 하나**: `SingleFlightInterceptor`가 Coil 요청을 URL별로 줄 세운다. 표시·프리페치·치수 요청이 겹쳐도 다운로드는 한 번이고, 뒤 요청은 디스크 캐시 적중으로 끝난다.
  이게 없으면 늦은 응답이 끝난 캐시 항목을 다시 쓰기로 열어 telephoto가 스냅샷을 못 얻는다(TROUBLESHOOTING §I-2).
- 내비게이션: Navigation Compose **타입 안전 라우트**(`@Serializable` `SetupRoute`/`HomeRoute`/`ArchiveRoute(id)`/
  `ReaderRoute(id, page)`, `ui/AppRoot.kt`). 문자열 라우트 금지.
- 리더 구성: `ReaderScreen`(호스트·크롬·시스템 UI·키) / `PagedReader`(LTR·RTL·세로, telephoto) /
  `WebtoonReader`(연속 스크롤) / `ReaderGestures`(탭 존) / `ReaderSettingsSheet`.
- 하드웨어 볼륨키: `MainActivity.onKeyDown/Up` → `ReaderKeyEvents`(SharedFlow) → 리더.
- **즐겨찾기(좋아요)** = LANraragi 북마크 기능(`/api/categories/bookmark_link`에 연결된 정적 카테고리). `data/FavoritesRepository`가
  링크된 카테고리 id와 멤버 arcid 집합을 들고 서재·상세가 공유한다. 서버에 저장되므로 폰/태블릿/웹 UI가 같은 하트를 본다.
  링크가 없으면 첫 토글 때 "즐겨찾기" 정적 카테고리를 만들어 연결한다(🔑). 북마크 API가 없는 구서버(404)는 기능을 숨긴다.
- **평점** = 아카이브 태그 `rating:1..5`(앱 규약). 서버에 태그로 저장되어 기기 간 공유·웹 검색(`rating:5`)·서버 정렬(`sortby=rating`)이
  된다. 쓰기는 `PUT /api/archives/{id}/metadata`에 title/tags/summary **세 값을 항상 함께**(방금 읽은 메타데이터 기준, form body) 보내
  서버가 생략 필드를 비우는 일을 막는다. "N점 이상" 필터는 서버 검색 문법에 OR가 없어 `start=-1`(전체)로 받아 클라이언트에서 거른다.
  로컬 전용 평점은 폰/태블릿이 갈라지므로 채택하지 않았다(결정).
- **카테고리 순서**: 서버에는 순서 개념이 없어(pinned만) 로컬 Room `category_order(serverId, categoryId, position)`에 저장.
  표시 정렬 `CategorySort` = 이름순(기본, 📌 먼저, 자연수 정렬 `NaturalOrder`) / 서버 순서 / 수동. 드래그 편집은 `sh.calvin.reorderable`.
- **탭 존은 화면이 아니라 표시된 이미지 기준**(`zoneOf(contentBounds)`): telephoto `transformedContentBounds`를 뷰포트에 클램프해
  좌우 30%/가운데 40%로 나누고, 이미지 밖 여백은 가까운 가장자리로 친다. 양면은 `spreadBounds`로 펼침 전체를 범위로 삼아 제본선이 가운데 존이다. 웹툰 모드의 탭/키는 항목 점프가 아니라 뷰포트 90% 스크롤.
- **뒤로 가기 계층**: 리더/상세 → pop, 기록/설정 탭 → 서재 탭, 서재에 검색·필터가 있으면 → 초기화, 그 다음에야 앱 종료(`BackHandler`).
  화면의 뒤로 가기 버튼·Esc는 `dropUnlessResumed`로 감싸 전환 중 두 번째 입력을 버린다. `enableOnBackInvokedCallback`은 `false`로 고정: 켜면 API 33+에서 BACK의 입력원을 알 수 없어 One UI의 "마우스 보조 버튼 = 뒤로"를 구분하지 못한다(예측형 뒤로 가기 애니메이션 포기, 결정).
- **크래시 로그**: `CrashLog`가 `files/crash/last-crash.txt`에 마지막 미처리 예외를 남기고 설정 → 정보에서 보기/공유/삭제. 외부 전송 없음.
  API 30+는 다음 실행 때 `ApplicationExitInfo`에서 네이티브 크래시·ANR·화면에 떠 있을 때의 강제 종료도 같은 파일에 남긴다.
- **페이지 치수 캐시(S-1)**: Room `page_info(serverId, arcid, pageIndex, width, height)` ← `PageInfoRepository` ← `PageImageStore.bounds()`
  (`inJustDecodeBounds`). `PageImageStore`는 모든 페이지 파일을 **Coil 디스크 캐시**(키 = 페이지 URL)에서 꺼내 쓰므로 치수 읽기·타일
  디코딩이 이미지를 두 번 내려받지 않는다. 치수는 필요한 페이지만(보이는 행 + 다음 2행, 시작 페이지) 게으르게 읽는다 — 전체를
  미리 읽으면 스트리밍 요구와 어긋난다(결정).
- **웹툰 타일링(P0-4 2단계)**: `buildWebtoonItems`가 페이지를 행으로 바꾼다. 크기 모름 → `Pending`(자리표시), 높이 ≤ 2048px →
  `Whole`(Coil이 컴포저블 크기로 디코딩, 실제 종횡비로 레이아웃), 그 이상 → ≤2048px `Tile` 여러 개를 `BitmapRegionDecoder`로
  화면 너비에 맞는 `inSampleSize`로 디코딩(소형 LRU). 행 key는 `page_tileIndex`라 Pending→Whole/Tile 0 전환에도 스크롤 앵커가 유지된다.
- **웹툰 모드 제안(P1-2)**: 시작 페이지의 높이가 너비의 2.5배 이상이고 작품별 모드가 없으면 스낵바로 "웹툰 모드로 볼까요?"(작품별 override).
- **양면 보기(P1-1)**: `buildSpreads`가 가로 뷰포트 + LTR/RTL에서 세로 페이지 둘을 한 슬롯으로 묶는다(표지 단독 옵션, 가로로 긴
  페이지는 단독, 크기 미확인은 세로로 가정 후 치수 도착 시 재묶음). 페이저는 **슬롯** 단위지만 현재 위치·진행률·점프는 **페이지**
  단위로 유지한다(묶음이 바뀌면 같은 페이지가 든 슬롯으로 이동). RTL은 앞 페이지를 오른쪽에. 탭 존은 슬롯 전체 기준(각 이미지
  bounds를 슬롯 좌표로 평행이동). 양면 모드에서만 앞뒤 ±4페이지 치수를 미리 읽는다.
- **웹툰 줌(S-4)**: `graphicsLayer` 스케일을 버리고 **레이아웃 줌** — LazyColumn을 뷰포트의 `scale`배 너비로 두고 `horizontalScroll`
  안에 넣는다. 높이·스크롤 범위·탭 존·타일 샘플 크기가 모두 줌을 따라가고, 줌 변경 시 첫 보이는 항목+오프셋을 비율로 재앵커한다
  (핀치 중심이 아닌 뷰포트 중심 기준 — `transformable`은 centroid를 주지 않음). 더블 탭: 1× ↔ 2×.
- **다음 작품 이어가기(P1-4)**: 리더를 연 목록(서재 검색 결과·탄코본 수록 순서·기록)의 arcid 목록을 `graph.readerQueue`에 넣고,
  `ReaderViewModel`이 마지막 3페이지 안에 들면 다음 항목(탄코본 제외)의 메타데이터를 한 번 받아 `nextArchive`로 둔다. 마지막 페이지에
  카드가 뜨고, 마지막 페이지에서 "다음" 탭/키를 누르면 `ReaderRoute(next)`로 교체(`popUpTo<ReaderRoute> inclusive`). 큐는 메모리에만.
- **밝기·색 필터(P1-3)**: 밝기는 `window.attributes.screenBrightness`(리더 안에서만, 나가면 `BRIGHTNESS_OVERRIDE_NONE`). 색 필터는
  v0.1.7부터 `saveLayer(paint.colorFilter = ColorMatrix)` 레이어(전 버전 동작). v0.1.4의 블렌드 방식(Saturation/Multiply)은 API 29+ 전용이라 Android 9에서 페이지를 덮었다(TROUBLESHOOTING H-10).
- **기기 간 동기화(v0.1.5)**: 서버(LANraragi)에는 임의 데이터를 둘 곳이 없어 **사용자가 고른 JSON 파일 하나**(SAF, 영구 권한)를
  두 기기가 공유한다 — Synology Drive/Google Drive/Nextcloud 등 문서 제공자가 파일을 옮긴다. `data/sync/SyncManager.sync()` =
  읽기 → 병합 → 다시 쓰기, 앱 시작(30초 스로틀)·백그라운드 진입·수동 버튼에서 실행. 병합 규칙(`SyncMerge`, 순수 함수·테스트):
  설정 묶음과 카테고리 순서는 `…ChangedAt`이 더 큰 쪽이 이김, 읽기 기록은 작품별로 `lastReadAt`이 큰 행, 검색 기록은 합집합(10개).
  다른 서버(host+port+path)의 기록·순서는 합치지 않는다. 파일에는 서버를 구분하는 주소(호스트·포트·경로, `user:pass@`는 제거)가 들어가고, **서버 주소 설정·API 키·캐시 크기·격자 너비·서재 정렬·밝기는 넣지 않음**(비밀/기기별).
  삭제는 v0.1.7부터 툼스톤으로 전파된다(삭제 후 다시 읽은 기록은 남음). 같은 형식으로 1회성 백업 내보내기/가져오기(병합)도 제공.
  평점·즐겨찾기는 이미 서버에 있어 동기화 대상이 아니다(앞의 결정 덕분).
- **페이지 썸네일 격자(P1-5)**: `POST /api/archives/{id}/files/thumbnails`로 전체 페이지 썸네일 생성을 요청하고 minion 작업이 끝나면
  `thumbnail?page=N&no_fallback=true`를 쓴다(no_fallback 없이 부르면 생성 전 자리표시 이미지가 그 URL로 캐시돼 버림). 구서버(404)·실패 시
  페이지 이미지를 Coil로 축소해 대체. 디코딩 실패 URL은 캐시에서 제거.
- **검색 자동완성·기록(P1-7)**: `GET /api/database/stats`를 검색창에 처음 포커스될 때 한 번 받아 메모리에 둔다. LANraragi 검색은 **쉼표로 항목을
  나누고 공백은 항목 안에 허용**(Search.pm 확인)하므로 마지막 쉼표 뒤 항목만 `ns:text$`로 바꾼다. 최근 검색 10개는 DataStore.
- **빠른 메뉴·리더 내 평점**: 서재 카드 길게 누르기 → 별점/즐겨찾기/NEW/처음부터 읽기/상세, 리더 마지막 페이지에 별점 카드.
  별점 쓰기는 `LrrApi.setRating()` 하나로 통일(최신 메타데이터를 읽고 title/tags/summary를 함께 PUT).
- **페이지 길게 누르기**: 공유(FileProvider, `cache/share/`만 노출), 기기에 저장(MediaStore, Android 10+, 권한 없음), 썸네일로 지정(🔑 PUT thumbnail).
- **앱 잠금(P2-2, v0.1.6)**: `AppLock`(순수 상태 + `shouldLock` 테스트) — 콜드 스타트 시 잠금, 백그라운드 후 유예 시간(즉시/1/5/30분)이 지나면 재잠금.
  잠금 화면은 전체를 덮는 불투명 컴포저블 + `BiometricPrompt`(BIOMETRIC_WEAK | DEVICE_CREDENTIAL, API 28+ 지원 조합). 켤 때 한 번 인증해
  이 기기에서 풀 수 있음을 확인한다. 화면 잠금이 사라진 기기에서는 가두지 않고 연다(fail-open, 개인용 뷰어의 위협 모델). 잠금 중 하드웨어 키
  페이지 넘김 차단. `MainActivity`는 BiometricPrompt 때문에 `FragmentActivity`. "최근 앱에서 숨기기" = `FLAG_SECURE`. 둘 다 동기화 제외.
- **웹툰 자동 스크롤**: 하단 바 ▶ → 메뉴가 숨겨진 동안만 `listState.scroll(Default) { withFrameNanos 루프로 scrollBy }`. 손가락 드래그(UserInput 우선순위)가
  블록을 취소하면 손을 뗀 뒤 0.7초 후 재개, 끝에 닿으면 멈추고 메뉴(마지막 페이지 카드) 표시. 속도 1~10 = 30~300dp/s.
- **웹툰 페이지 간격**: 페이지의 마지막 행 아래에만 여백(`isPageEnd`) — 한 페이지의 타일 사이에는 넣지 않는다.
- **서재 목록 보기**: 같은 그리드를 `GridCells.Fixed(1)` + `ArchiveListRow`(표지·제목·작가/시리즈·페이지/진행률·★·♥)로. 기기별 설정(동기화 제외).
- **연속 보기(v0.1.7)**: 읽기 방향에 `CONTINUOUS_LTR`/`CONTINUOUS_RTL`(가로 연속, 끌어서) 추가 — `HorizontalStripReader`(LazyRow, RTL은 reverseLayout,
  페이지 폭 = 화면 높이 × 치수 캐시의 종횡비, 줌 없음). 하단 바 "연속 보기" 버튼은 `continuousToggle()`(순수 함수): 넘김 모드 → 웹툰(세로 연속),
  연속 → 직전 선택(없으면 기본값; 기본값도 연속이면 RTL 넘김). 판별은 `ReadingModes.kt`의 `isContinuous/isRightToLeft/isHorizontalContinuous`.
- **전체 페이지 화면(v0.1.7)**: 상세 → "전체 페이지" → `PagesRoute(id)` `PageOverviewScreen`. 썸네일 생성/대체 로직은 `PageThumbnailSource`로 빼서
  리더 격자 시트와 공유, 격자 UI도 `PageThumbnailGrid` 하나. 셀 크기 5단계(확대/축소 버튼), 탭하면 그 페이지부터 리더.
- **키보드·리모컨·터치패드(Rii i4 등, v0.1.7)**: `MainActivity.dispatchKeyEvent`에서 가로챈다(Compose 포커스 이동이 방향키/Enter를 먼저 먹기 때문).
  매핑은 `ReaderKeyEvents.map()`(순수 함수·테스트): 방향키/PgUp·Dn/Space/Enter/미디어 이전·다음 = 넘김(Shift+Space·Backspace = 이전),
  Home/End, M·메뉴 키 = 메뉴, G = 페이지 목록, W = 연속 보기, A·재생/일시정지 = 웹툰 자동 스크롤, Esc = 나가기. 방향키만 길게 누르면 반복.
  마우스: 오른쪽 클릭 = 메뉴(리더 루트 `pointerInput`, `PointerEventPass.Initial`에서 소비. One UI가 BACK으로 보내면 `map`이 메뉴로 바꿈).
  휠·두 손가락 스크롤 = `MainActivity.dispatchGenericMotionEvent` → `ReaderKeyEvents.onWheel`: 넘김 모드 280ms에 1장, 웹툰·가로 연속은 플랫폼 배율로 애니메이션 없이 이동. `ACTION_SCROLL`이 리더의 Compose까지 오지 않아 키와 같은 경로로 처리한다(TROUBLESHOOTING §I-6). 가로 축은 우→좌 모드에서 부호를 뒤집는다.
  리더가 열려 있는 동안 `decorView.descendantFocusability = FOCUS_BLOCK_DESCENDANTS`: 터치 모드에서 첫 탐색 키가 소비되는 것을 막는다(§I-7). 닫히는 중인 리더(lifecycle STARTED 미만)는 키·휠을 받지 않는다(§I-10).
- **큰 페이지**: 아는 페이지 중 2000만 화소 이상이 있으면 넘김 모드가 양옆 슬롯을 미리 구성하지 않는다(프로그레시브 JPEG 디코더 하나가 100MB 이상, §I-5).
- **넘김 모드 이동은 슬롯 단위**: 탭·키·휠은 `stepEvents(±1)`로 페이저 슬롯을 움직이고, 경계를 넘으면 `onPastEdge`. 페이지 번호 점프(슬라이더·목차·격자)만 `jumpEvents`.
- **리더 세션**: 창 상태(밝기·화면 켜짐·컷아웃·회전)와 키 활성은 ref-count된 세션이 소유, 마지막 리더가 나갈 때만 복구. 키는 최신 세션만 처리.
- **동기화 삭제 전파**: Room v4 `history_tombstone` + 파일 `deletedProgress`(90일). 검색 기록은 합집합 대신 `searchesChangedAt` 최신 승리.
  "평문 HTTP 허용"은 기기별로 변경(동기화 제외). 앱 잠금 화면은 전체 화면 Dialog 창.
- 의도적으로 하지 않은 것: 멀티모듈, DI 프레임워크, `strings.xml` 분리(개인용·한국어 단일; 공개 배포 시 재검토).

## 4. LANraragi API 메모 (소스 `tools/openapi.yaml`, `Controller/Api/*.pm` 확인)
| 용도 | 엔드포인트 | 비고 |
|---|---|---|
| 서버 정보 | `GET /api/info` | `server_tracks_progress`, `nofun_mode`, `archives_per_page`; 구버전은 불리언이 0/1 |
| 검색 | `GET /api/search?filter&category&start&sortby&order&newonly&untaggedonly&hidecompleted&groupby_tanks` | 응답 `{data:[Archive], recordsFiltered, recordsTotal}`; `start`는 오프셋, 페이지 크기는 서버 설정 |
| 무작위 | `GET /api/search/random?count&filter&category&newonly&untaggedonly&groupby_tanks` | 응답 `{data:[...]}` |
| 메타데이터 | `GET /api/archives/{id}/metadata` | `toc`는 `[{name,page}]` |
| 페이지 목록 | `GET /api/archives/{id}/files[?force=true]` | 최신: `{pages:[...]}` 동기 반환. 구버전: `{job, pages:[]}` → `/api/minion/{job}` 폴링 |
| 페이지 이미지 | `GET /api/archives/{id}/page?path=...` | `files`가 준 경로(`./api/...`)를 그대로 사용. 리버스프록시 서브패스 포함됨 → `LrrUrls.resolvePageUrl` |
| 썸네일 | `GET /api/archives/{id}/thumbnail`, `GET /api/tankoubons/{id}/thumbnail` | |
| 진행률 | `PUT /api/archives/{id}/progress/{page}` | **1-based**. 서버가 진행률 추적 꺼져 있으면 오류 → 무시 |
| NEW 플래그 | `DELETE/PUT /api/archives/{id}/isnew` | |
| 카테고리 | `GET /api/categories` | `pinned`가 0/1 또는 문자열 |
| 묶음(tankoubon) | `GET /api/tankoubons/{id}/full` | `{result:{id,name,summary,tags,archives,full_data:[Archive]}}` |
| 묶음 순서 | `GET /api/archives/{id}/tankoubons` → `{tankoubons:["TANK_…"]}`, `GET /api/tankoubons/{id}` → `{archives:[id…]}` | 구서버는 앞의 것이 404, 뒤의 것은 `{result:{archives}}` |
| 북마크 링크 | `GET /api/categories/bookmark_link` → `{category_id}` (""=없음), `PUT /api/categories/bookmark_link/{id}` 🔑 | 구서버는 404 |
| 카테고리 편집 | `PUT /api/categories?name&pinned` 🔑 → `{category_id}`, `PUT/DELETE /api/categories/{catId}/{arcid}` 🔑 | 정적 카테고리의 `archives`에 멤버 arcid |
| 메타데이터 수정 | `PUT /api/archives/{id}/metadata` (title, tags, summary) 🔑 | **덮어쓰기** — 세 값을 항상 함께 보낼 것(form body) |
| 전체 검색 | `GET /api/search?start=-1` | 0.8.2+: 페이지 없이 전체 결과. `sortby`는 임의 네임스페이스 허용(`rating`, `artist`…) |
| 페이지 썸네일 | `POST /api/archives/{id}/files/thumbnails` → 200(모두 있음) / 202 `{job}`; `GET …/thumbnail?page=N&no_fallback=true` | page는 1-based. no_fallback 없으면 생성 전 자리표시 이미지 |
| 썸네일 지정 | `PUT /api/archives/{id}/thumbnail?page=N` 🔑 | 표지 변경 후 앱 캐시의 썸네일 URL을 지울 것 |
| 태그 통계 | `GET /api/database/stats?minweight&hide_excluded_namespaces` → `[{namespace,text,weight}]` | 자동완성 |
| 파일 감시자 | `GET /api/shinobu` 🔑 → `{is_alive, pid}`, `POST /api/shinobu/rescan` 🔑(filemap 초기화 + 재시작 = 전체 재스캔), `POST /api/shinobu/restart` 🔑 | 구서버 404 |
| 미태그 | `GET /api/archives/untagged` → `[arcid…]` | 웹 UI 일괄 태깅과 같은 기준 |
| 플러그인 | `GET /api/plugins/metadata` 🔑, `POST /api/plugins/queue?plugin&id&priority` 🔑 → `{job}` | 작업은 결과만 계산, **저장 안 함** → `GET /api/minion/{job}/detail` 🔑의 `result.data`를 앱이 `PUT metadata`로 씀 |
| 썸네일 재생성 | `POST /api/regen_thumbs?force=` 🔑 → `{job}` → `GET /api/minion/{job}` | |
| 검색 캐시 | `DELETE /api/search/cache` 🔑 | |
| 인증 | 헤더 `Authorization: Bearer base64(api_key)` | No-Fun 모드면 모든 API에 필요 |

`arcid`가 `TANK_`로 시작하면 탄코본(묶음). 검색 결과에 섞여 나옴(`groupby_tanks=true`).

## 5. 뷰어 기능 (구현됨)
읽기 방향 LTR/RTL/세로 넘김/웹툰(연속 스크롤) · 핀치/더블탭 줌(telephoto) · 이미지 맞춤
(화면/가로/세로) · 배경색 · 탭 존(가장자리 이전/다음, 가운데 메뉴) · 볼륨키 · 화면 켜짐 유지 ·
회전 잠금 · 페이지 슬라이더(RTL 반전) · 목차(TOC) 점프 · 페이지별 재시도 · 미리 받기 ·
로컬+서버 진행률 저장/이어 읽기 · NEW 자동 해제 · 몰입 모드(시스템 바 숨김).

## 5b. 서재 · 평점 · 즐겨찾기 (세션 2, v0.1.1)
정렬 추가일/제목/최근 읽음/평점/작가/시리즈/그룹 + 임의 네임스페이스 입력 · 즐겨찾기 칩(북마크 카테고리) · 평점 N점 이상 칩 ·
카드에 ♥/★N 배지 · 상세 화면 하트 토글 + 별 5개 · 카테고리 정렬 모드와 드래그 순서 편집 화면 · 키보드 페이지 키 ·
펀치홀 컷아웃 영역까지 그리기 · 뒤로 가기 계층 · 서버 응답 오류로 건너뛴 항목 수 표시.
v0.1.2: 페이지 치수 캐시 · 웹툰 세로 스트립 타일링(2048px 밴드, 영역 디코딩) · 실제 종횡비 레이아웃 · 웹툰 모드 제안 스낵바.
v0.1.3: 가로 모드 양면 보기(표지 단독·가로 페이지 단독 옵션) · 웹툰 레이아웃 줌(1~3×, 더블 탭 2×).
v0.1.4: 마지막 페이지에서 다음 작품 카드/넘김 · 리더 밝기(1~100%) · 색 필터(흑백/세피아/따뜻하게).
v0.1.7: 가로 연속(끌어서) 모드 · 연속 보기 버튼 · 전체 페이지 화면 · 키보드/리모컨/터치패드 최적화(Rii i4 등) · 전체 코드 검토 반영.
v0.1.6: 앱 잠금·최근 앱 숨기기 · 웹툰 자동 스크롤·페이지 간격 · 서재 목록 보기.
v0.1.11(후보): **서재 뒤로 가기 = 보기 스택.** 검색·태그·카테고리·즐겨찾기·칩·평점·정렬 변경(`LibraryViewModel.isNavigational`)은 직전 보기(쿼리·검색어·
받아둔 항목·개수·스크롤)를 메모리 스택(최대 10)에 넣고, 뒤로 가기는 네트워크 없이 그 보기를 복원한다. 스택이 비면 필터 초기화, 그다음 앱 종료.
바꾼 조건을 도로 되돌리면(칩 끄기, "전체", ✕) 새로 쌓지 않고 그 보기를 복원한다. 치다 만 검색어는 뒤로 한 번에 글자만 사라진다. 상세의 태그 탭으로 떠난 보기는 출발
`arcid`를 기억해 뒤로 가면 그 상세를 다시 연다. 정렬은 기기별 설정(`librarySortBy`/`libraryOrder`, 동기화 안 함)으로 남는다. 현재 쿼리·검색어만 `SavedStateHandle`에 저장하므로
**프로세스가 종료됐다 복원되면 스택과 2페이지 이후 스크롤은 사라진다(알려진 한계).** 홈 탭 전환은 `SaveableStateHolder`로 탭별 스크롤을 보존. 다른 화면 → 서재 요청은 `AppGraph.pendingLibraryRequest`(sealed `LibraryRequest`).
설계: `docs/design/2026-12-library-back-stack.md`, `2026-12-bundle-a.md` A2.
v0.1.11(후보): **길게 누르기 = 탭의 반대.** 서재 카드(탭=상세)는 길게=빠른 메뉴, 이어 읽기 줄·기록 탭(탭=리더)은 길게=상세 직행이고 빠른 메뉴는 항목의 ⋮ 버튼.
빠른 메뉴는 세 곳이 같은 시트(`ArchiveQuickController` + `ArchiveQuickSheetHost`)를 쓰고, 처음부터 전체 높이로 열리며 "상세 보기"가 높이가 고정된 헤더 바로 아래에 있다
(메타데이터가 늦게 와도 그 행은 움직이지 않는다).
진행률 맥락(이어 읽기·기록)에서는 "완독으로 표시"(실행 취소 가능, 서버 진행률은 전진만)와 "기록에서 삭제"(툼스톤)가 추가되고, 서버에서 지워진 작품은
축소 시트(기록 삭제·다시 시도·상세)로 연다. 설계: `docs/design/2026-12-continue-reading-long-press.md`, `2026-12-bundle-a.md` A1.
v0.1.5: 동기화 파일·백업 · 카드 빠른 메뉴 · 리더 마지막 페이지 별점 · 페이지 격자 · 검색 자동완성/기록 · 이어 읽기 줄 · 페이지 공유/저장/썸네일 지정 · 넘김 애니메이션.

## 5c. 서버 스캔·정리 (v0.1.11 후보)
설정 → 서버 → "서버 스캔·정리"(`ServerScanRoute`)와 서재 필터 줄의 **"새 파일 찾기"** 칩. 두 스캔이 한 상태(`ServerScanController.Scan`)를 쓴다.
- **새 파일 찾기**(기본) = `POST /shinobu/restart`: 감시자가 다시 시작하며 filemap에 없는 파일만 등록하는 차등 스캔. **전체 재스캔**(보조) = `/shinobu/rescan`: filemap을 지우고 전부 다시 확인.
- 서버에 "스캔 끝" 신호가 없어 작품 수를 3초마다 본다. 변화가 없으면 60초(전체 3분) 뒤 "아직 새 작품이 없습니다", 첫 변화 뒤 30초 조용하면 "+N권", 최대 10분. **"완료"라고 말하지 않는다.**
  시작 전 작품 수를 못 읽었으면 증가분을 표시하지 않는다. 제한은 경과 시간이 아니라 폴링 횟수로 센다.
- 진행 중 재요청은 거부(앞 스캔이 죽는다), 태깅도 거부(서버 자동 플러그인과 메타데이터 덮어쓰기 경합). 메타데이터 PUT 423(잠김)은 새로 읽어 2회 재시도.
- 쓰기 조건은 `키 있음 || (info 읽음 && 비밀번호 없음)`. v0.1.12부터 `data/WriteAccess` 한 곳에서 정하고 별점·즐겨찾기·신규·썸네일 지정·카테고리·스캔이 모두 따른다(§5g).
- 서재는 배너 한 줄(진행/결과/보기/닫기)로 보여 주고, 서재가 필터 없이 맨 위일 때만 스스로 새로고침한다(`onScanCount`). 폴링 루프는 컨트롤러가 잠금으로 하나만 돌린다.

그 밖: 미태그 작품에 메타데이터 플러그인 일괄 실행(서버 계산 + 앱이 태그 덧붙여 저장, 동시 3개), 썸네일 재생성, 검색 캐시 비우기. 모든 쓰기는 확인 다이얼로그를 거친다.
상태는 `AppGraph.serverScan`(`data/ServerScanController`, 순수 Kotlin)에 있어 화면을 나가도 유지되고, 상태 폴링은 서재(홈)나 스캔 화면이 보일 때만 한다.
빈 서재(필터 없음)에도 진입 버튼. 설계: `docs/design/2026-12-server-scan.md`(§10 구현 메모), `2026-12-bundle-a.md` A4.

## 5d. 진행률 규칙 (현재 구현, v0.1.12 묶음 B0에서 표와 테스트로 고정)
쪽 번호는 앱 안에서 0부터, 서버(`progress`)는 1부터 센다. "완독" = 로컬은 `page >= pageCount-1`, 서버는 `progress >= pagecount`.
2~5행의 계산은 순수 함수 `resumePage()` 하나이고 리더와 빠른 메뉴의 "이어 읽기 (Np)"가 함께 쓴다(P `where reading goes on`).
한 행을 바꾸면 **표와 테스트를 같은 커밋에서** 고친다. 테스트: `ReaderViewModelInitTest`(R), `ReadingProgressRepositoryTest`(P), `SyncMergeTest`(S), `ArchiveQuickControllerTest`(Q).

| # | 상황 | 규칙 | 테스트 |
|---|---|---|---|
| 1 | 쪽을 지정해 열기(목차·전체 페이지·처음부터 읽기 = 0) | 지정한 쪽. 로컬·서버 값은 보지 않는다 | R `reading from the start…` |
| 2 | "이어서" 열기(`-1`), 둘 다 읽는 중이거나 한쪽만 있음 | 로컬과 서버 중 **큰 쪽** | R `resuming starts at the later…` |
| 3 | `-1`, 로컬이 완독 | 0쪽(다시 읽기). 서버 값은 보지 않는다 | R `a book finished here…` |
| 4 | `-1`, 로컬 기록 없음 + 서버 완독 | 0쪽(다시 읽기) | R `a book finished here…` |
| 5 | `-1`, 로컬은 읽는 중 + 서버만 완독 | 마지막 쪽(0쪽이면 서버를 1로 되감는다, TROUBLESHOOTING §K-12) | R `a book finished on another device only…` |
| 6 | 리더의 새로고침·다시 시도 | 지금 보던 쪽 | R `refreshing stays…` |
| 7 | 프로세스 종료 뒤 복원 | `SavedStateHandle`의 쪽(지정 쪽보다 우선) | R `a reader recreated…` |
| 8 | 쪽이 바뀜 | 0.7초 뒤 로컬에 **덮어쓰기**(뒤로 넘겨도), 서버도 같은 쪽으로(뒤로도 간다) | R `rule 8…` |
| 9 | 서버 저장 조건 | "서버에 읽기 진행률 저장" 켬 **그리고** 서버의 진행률 추적 켜짐. 실패는 조용히 무시(다음 쪽에서 다시 보내고, 추적 여부도 읽을 때까지 다시 묻는다) | R `rule 9…` |
| 10 | 리더를 닫음 | 기다리지 않고 바로 저장. 건너뛰는 것은 현재 쪽의 저장이 이 기기와 서버 모두 끝났고 **그 뒤에 이 리더가 아무것도 쓰지 않았고 쪽도 넘기지 않았을 때**뿐이다(상세에 가려져 있던 리더의 쪽은 더 오래된 것일 수 있다). 다른 쪽에 갔다 돌아왔으면 다시 저장한다(TROUBLESHOOTING §M-11) | R `rule 10…` 6개 |
| 11 | 동기화 병합 | 작품마다 `lastReadAt`이 **최신**인 행. 쪽 번호의 크기는 보지 않는다 | S `newer remote…`, R `two devices…` |
| 12 | 동기화의 삭제(툼스톤) | 삭제 뒤에 다시 읽은 행만 살아남는다 | S `a deletion on the other device…`, `a local deletion…` |
| 13 | 완독으로 표시(이어 읽기·기록·서재 카드) | 로컬을 마지막 쪽으로. 로컬 기록이 없으면 서버의 `pagecount`로 새 행을 만든다. 쪽 수를 어디서도 모르면 아무것도 안 한다. 서버에는 실행 취소 없이 스낵바가 끝난 뒤 마지막 쪽을 보낸다 | P `markCompleted…`, `a book never read here…`, Q |
| 14 | 완독 표시의 실행 취소 | 로컬을 이전 쪽으로(`lastReadAt`은 지금). 새로 만든 행이었으면 **툼스톤 없이** 지운다(툼스톤은 다른 기기의 기록까지 지운다). 서버에는 아무것도 보내지 않는다 | P `undo…`, Q, R `undoing the completion…` |
| 15 | 기록에서 삭제 | 로컬 행만 지우고 툼스톤을 남긴다. 서버 진행률은 그대로 | P, Q, R `a deleted history row…` |

**규칙끼리 충돌하는 곳** (고치지 않고 테스트로 지금 동작만 고정, BACKLOG 세션 8):
- **충돌 K1** (3 ↔ 11): 이 기기에서 완독한 책을 다른 기기에서 다시 읽는 중이면, 동기화 전에는 0쪽에서 열리고(서버 값을 안 봄) 서버 진행률도 되감긴다. 동기화 뒤에는 다른 기기의 쪽에서 열린다.
- **충돌 K2** (2 ↔ 11): 열 때는 "큰 쪽", 동기화는 "최신"이다. 다른 기기에서 처음부터 다시 읽기 시작했으면 동기화 전에는 이 기기의 옛(더 큰) 쪽에서 열린다. 서버 진행률에는 시각이 없어 어느 쪽이 최신인지 알 수 없다.
- **충돌 K3** (2 ↔ 15): 기록을 지워도 서버 진행률이 남아 있어 다시 열면 1쪽이 아니라 서버의 쪽에서 열린다.

## 5e. 끊기는 망 대응 (v0.1.12)
주 사용 환경이 집 밖의 이동통신이다. 오프라인 저장은 하지 않는다.
- **GET 자동 재시도** `data/RetryInterceptor.kt`: 설정한 서버만, 1초·3초 뒤 최대 2번, 첫 시도부터 45초까지. 쓰기는 반복하지 않는다. 최대 대기 표와 이유는 TROUBLESHOOTING §M-1.
  인터셉터 순서는 인증·평문 차단 → 재시도 → (OkHttp) → 네트워크 인터셉터. 상태는 `NetworkStatusTracker` → `AppGraph.networkStatus` → `loadingText()`.
- **그림 요청 순서** `PageRequestQueue`(Coil 인터셉터): 미리 받기는 동시 2개, 화면의 쪽은 제한 없음. 같은 URL을 기다리던 요청은 앞 요청의 네트워크 오류를 함께 받는다(§M-3).
- **데이터 절약**(동기화되는 설정 2개): 종량제 네트워크에서 미리 받기 장수 `prefetchPagesMetered`(기본 1), 업데이트 APK는 종량제에서 받지 않음 `updateOnUnmeteredOnly`(기본 켬, "그래도 받기" 가능, 확인은 계속).
  판별은 `NetworkMeter`(`ConnectivityManager.isActiveNetworkMetered`) 하나로 주입한다. 연결이 바뀌었을 때 알아서 받기 시작하지는 않는다.
- **서재**: 더 받기 실패는 `loadMoreError`로 멈춤, 사용자의 새로고침(`refreshAll`)은 카테고리·즐겨찾기도 함께(§M-2).

## 5f. 리더 흐름 (v0.1.12)
- **메뉴 자동 숨김**: 책을 연 뒤 첫 앞으로 넘김/스크롤에서 한 번. 점프(슬라이더·목차·격자·Home/End)와 뒤로 넘김은 세지 않는다. 판별은 각 리더가 하고(`onForward`), 손가락은 중첩 스크롤(`DragWatcher`)로 본다: 앱이 시작한 스크롤은 거기로 오지 않는다.
- **끝에서**: `endAction`(순수 함수). 새로 누른 키·탭 첫 번째 = 끝 카드, 두 번째 = 다음 작품. 누르고 있는 키는 아무것도 안 하고, 휠·손가락은 카드까지만. 앞 넘김이 끝나기 전에 눌러 둔 입력은 버린다(`PageStep.at`).
  카드는 메뉴가 보이거나 끝에서 더 넘기려 했을 때만. ✕는 그 리더 동안. 연속 모드도 같다. 카드는 손가락 아래에 나타날 수 있어, 나타난 뒤 0.6초 동안 별과 ✕는 눌리지 않고 카드 위의 탭은 버린다.
- **다음 권**(`data/NextArchiveResolver`): 묶음 순서 → 제목 번호(`SeriesTitle`, 순수 함수) → 열어 온 목록(`readerQueue`). 마지막 3쪽에서 한 번 조회하고 앞의 둘은 합쳐 8초까지, 실패는 조용히 다음 단계로.
  목록 단계에서는 같은 시리즈의 이번 권 이하와 묶음에서 앞에 있던 책을 건너뛴다(목록이 최신순이면 방금 읽은 권이 "다음"에 온다). 번호가 있는 책인데 후보의 제목을 못 읽으면 제안하지 않는다. 남는 것이 없으면 카드에 다음 작품이 없다.
  확실하지 않은 제목(연도·해상도·범위·부제가 뒤에 붙은 것)은 번호가 없는 것으로 본다: 틀린 "다음 권"이 목록으로 돌아가는 것보다 나쁘다. 카드 문구는 "다음 권" / "다음 작품".
- **"다음 작품"으로 열린 리더**는 `ReaderRoute.menus = false`로 메뉴 없이 시작한다.
- **제목 탭 = 상세**(`ArchiveRoute`를 리더 위에). 가려진 리더는 구성에서 빠지며 창 상태를 복구하고, 돌아오면 다시 설정한다(세션 ref-count). 상세·전체 페이지에서 리더를 열면 아래 리더는 스택에서 뺀다(`openReader`).

## 5g. 쓰기 규칙과 제자리 갱신 (v0.1.12)
- **`WriteAccess`**(`AppGraph.writeAccess`): 마지막으로 읽은 서버 정보를 서버 주소와 함께 기억한다. 서재·리더·스캔 화면 중 누가 `/api/info`를 읽든 알려 준다(`onServerInfo`). 아직 못 읽었으면 "API 키가 있는가"만으로 정한다.
- **방금 연 책만 다시 읽기**: 상세나 리더가 닫히면(`onCleared`) 그 작품 id를 `AppGraph.changedArchives`에 넣는다. 리더는 마지막 쪽을 서버에 **보낸 뒤에** 넣는다. 서재가 화면에 있을 때 꺼내 그 작품만
  `metadata`로 읽어 목록과 저장된 이전 보기에서 제자리 교체한다. 순서·스크롤·개수는 그대로이고, 필터에 더는 맞지 않아도 카드는 남는다(다음 새로고침 때 정리). 묶음 id와 목록에 없는 책은 건너뛴다.
- **빠른 메뉴**(서재 카드·이어 읽기·기록·묶음 상세의 책): 맨 위가 "읽기 / 이어 읽기 (Np)"(리더에 `-1`), 그다음 "상세 보기". 이 둘은 메타데이터가 늦게 와도 움직이지 않는다. 완독 표시는 시트를 닫는다(스낵바의 "실행 취소"가 가려지지 않게).
- **"카테고리에 추가…"**(`CategoryPicker`, 빠른 메뉴와 상세): 열 때마다 `/api/categories`를 새로 읽고, 정적 카테고리만 보인다. 동적 카테고리와 북마크 카테고리(하트가 대신함)는 뺀다. 누르면 그 카테고리의 `archives`만 고치고
  서재에는 바뀐 카테고리 목록을 넘긴다. 서재 목록은 다시 받지 않으므로, 지금 보고 있는 카테고리에서 빼도 카드는 다음 새로고침까지 남는다.
- **무작위**: 서버의 `/search/random`에 현재 조건을 모두 보낸다(완독 숨김 포함). 평점 필터는 서버가 모르지만 그 보기는 전체 결과를 이미 갖고 있어 앱이 고른다. 고를 것이 없으면 스낵바.
- **검색창**: 커서와 한글 조합은 화면의 `TextFieldValue`가, 글자는 ViewModel이 갖는다(TROUBLESHOOTING §M-10).
- **용어**: 화면에는 "묶음", "신규", "전체 페이지", "처음부터 읽기"만 쓴다(탄코본·NEW·페이지 목록 아님).
- **상세 화면의 변경**(신규·평점)은 성공한 뒤 그 값만 바꾼다. 화면 전체를 다시 읽지 않아 스크롤이 유지된다.

## 6. 자체 업데이트 설계
1. `GET https://api.github.com/repos/{owner}/{repo}/releases/latest` (하루 1회 자동 + 수동).
2. 태그 `vX.Y.Z` → `Version` 비교 (`BuildConfig.VERSION_NAME`).
3. APK 자산 스트리밍 다운로드하며 SHA-256 계산 → `SHA256SUMS.txt`(또는 GitHub 자산 `digest`)와 대조.
   체크섬이 없으면 설치 거부. 종량제 네트워크면 시작하지 않고 `State.WaitingForWifi`(§5e).
4. `PackageManager.getPackageArchiveInfo(GET_SIGNING_CERTIFICATES)`로 패키지명·versionCode·
   **서명 인증서 SHA-256이 실행 중인 앱과 동일**한지 확인.
5. `PackageInstaller` 세션으로 설치. `USER_ACTION_NOT_REQUIRED`(API 31+) → 이 앱이 "설치자"가
   된 이후(두 번째 자체 업데이트부터)는 확인 대화상자 없이 조용히 갱신될 수 있음.
   첫 자체 업데이트는 "알 수 없는 앱 설치" 권한 1회 허용 + 시스템 확인 화면.
- 디버그 빌드는 `applicationId`에 `.debug` 접미사 → 릴리스 APK와 패키지가 달라 업데이트 불가(의도).
- 버전 번호는 **태그에서 파생**(`-PappVersionName/-PappVersionCode`), 코드에 하드코딩하지 않음.
  versionCode = major*1_000_000 + minor*1_000 + patch. 접미사(`-beta.1`) 태그는 정식판과 versionCode가 겹치므로 릴리스하지 않는다.
- 릴리스 워크플로는 `checks`(비밀 없음) → `build`(서명, Environment `release`) → `publish`(쓰기 권한)로 나뉜다. 앱이 기대하는 자산은
  `.apk` 하나와 `SHA256SUMS.txt`이므로 파일 이름을 바꾸지 않는다. 태그 없이 시험하려면 `dry_run`(TROUBLESHOOTING §L).

## 7. 서명/설치 경고에 대한 사실
- Play 미배포 앱은 Android가 "출처를 알 수 없는 앱" 1회 허용(설치 주체 앱별) 및 Play Protect
  검사 안내를 띄운다. 이는 **서명으로 없앨 수 없다**. 할 수 있는 최소화:
  - 릴리스 키로 일관 서명(v3 필수, v2 블록도 넣지만 minSdk 28에서는 사용되지 않음, v4 idsig 동봉; v1은 불필요/비활성)
    → "업데이트"
    로 인식되어 재설치/데이터 손실 없음.
  - 첫 설치 후 앱 자체가 업데이트를 설치 → 브라우저/파일앱 경고 대신 앱 내 흐름.
  - targetSdk 최신, 불필요 권한 없음, `allowBackup=false`, 평문 트래픽은 설정으로 제한.
- Play Protect "알 수 없는 개발자" 경고는 Galaxy에서도 표시될 수 있음(무시 가능).

## 8. 보안 설계 요약
- API 키: Android Keystore AES-256-GCM(`SecureStore`)으로 암호화해 DataStore에 저장. 화면에는 다시 보여 주지 않는다(바꾸기·삭제만).
- 앱 잠금: 유예 시간은 부팅 후 경과 시간으로, 최근 앱 미리보기 가림 포함. 보호를 끄는 설정은 인증(`confirmIdentity`)을 거치고, 인증이 불가능한 기기에서는 통과시킨다.
- 외부 인텐트: `MainActivity`는 시작 인텐트의 extra·data를 모두 버린다(Navigation 딥링크로 내부 화면을 여는 경로 차단, TROUBLESHOOTING §M-6).
- 네트워크 보안 구성: 시스템 CA + **사용자 설치 CA** 신뢰(자체 서명 HTTPS NAS 지원), 평문 허용
  (LAN 전제) + 앱 설정으로 차단 가능. 외부 노출 서버는 HTTPS 권고(UI 경고).
- 요청이 갈 수 있는 곳: 서버로 보낸 요청은 다른 호스트로 리다이렉트되지 않고, https → http는 항상 거부(`ServerGuardInterceptor`). 서버가 준 페이지 URL은 같은 스킴·호스트·포트만. API 응답 64MB 상한(TROUBLESHOOTING §M-4).
- 컴포넌트 노출 최소: 런처 Activity만 exported, `taskAffinity=""`(태스크 하이재킹 완화). FileProvider는 페이지 공유용 `cache/share/`만.
- R8 minify + 리소스 축소, `dependenciesInfo` 비활성(Play 전용 암호화 블롭 제거).
- CI: CodeQL, Trivy(의존성/시크릿/설정), gitleaks, Android Lint(SARIF), mobsfscan,
  Dependency Review. Release 워크플로는 Trivy CRITICAL/HIGH(수정판 존재)에서 중단. 액션은 전부 커밋 SHA로 고정(TROUBLESHOOTING §L-2).

## 9. 버전 핀 이유
클라우드 세션에서 로컬 빌드가 안 되므로 "확실히 존재하고 서로 호환되는" 조합을 고정했다.
AGP 8.10.1(Gradle ≥ 8.11.1 요구) + Gradle 8.14.3 + Kotlin 2.1.21(Compose 컴파일러 플러그인 동일 버전)
+ KSP **2.1.21-2.0.1**(Kotlin 버전과 접두사가 정확히 일치해야 함) + Room 2.7.1(KSP2 지원).
Coil **3.2.0**: telephoto의 `zoomable-image-coil3` POM이 coil-compose 3.2.0 · Kotlin 2.1.21 · Compose 1.8.0에
의존함을 Maven Central에서 확인하고 맞춤. 올릴 때는 반드시 CI 통과를 확인하고 `docs/TROUBLESHOOTING.md`에 결과를 남긴다.
telephoto **0.19.0**(v0.1.9에서 0.16.0 → 0.19.0): 디스크 캐시 항목이 없을 때 앱을 죽이지 않고 서브샘플링 없는 이미지로 대체한다(#106, TROUBLESHOOTING §I-2). Coil·Compose·Kotlin 요구 버전은 같다.

## 10. 보류/미구현 (아이디어)
- 오프라인 다운로드(아카이브 통째 저장) — 요구사항이 스트리밍이라 제외. 캐시가 대체.
- 여백 자르기, 이미지 저장/공유. (양면 보기·즐겨찾기는 구현됨)
- 서버 여러 대 프로필.

## 11. 앱 아이콘 (v0.1.9)
- 적응형 아이콘만 둔다(`mipmap-anydpi/ic_launcher.xml`, minSdk 28이라 PNG 대체본 불필요): 바탕 자주 `#A21CAF`, 앞면 흰 만화 쪽(칸 4개, 오른쪽 아래 칸만 `#F0ABFC`), 테마 아이콘용 `ic_launcher_monochrome`(같은 그림, 구멍은 evenOdd).
- 그림은 108 좌표계의 가운데 66dp 원 안에 둔다(런처가 원·둥근 네모로 자른다).
- 원본은 저장소 밖 `C:\dev\app-icons\gen.py`(개인 앱 아이콘을 한곳에서 그려 서로 다른 색·그림으로 구별). 고칠 때는 거기서 다시 뽑아 복사한다.
