# 서버 스캔 · 정리 (콘텐츠 폴더 재스캔, 미태그 작품 자동 태깅, 썸네일 재생성)

상태: **구현됨(v0.1.11 후보, 커밋 9e2fbd7, 수정 f0f571f)** (설계 2026-12-16, 설계 세션 · 구현 같은 날, CI·Security Scan 녹색 — 실기기/에뮬레이터 미확인) · 대상 버전: v0.1.11 후보
→ `2026-12-bundle-a.md`로 일부 대체 (기본 동작·완료 판정·진입점·쓰기 조건).

## 1. 배경 — "아카이브 스캔"의 해석
사용자 제안: "아카이브 스캔 기능". NAS에 파일을 넣는 사용자의 실제 작업 흐름에서 "스캔"이 뜻할 수 있는 것:
| 해석 | 내용 | 판단 |
|---|---|---|
| **(a) 서버 콘텐츠 재스캔** | LANraragi의 파일 감시자(Shinobu)가 새 파일을 못 잡거나 늦을 때 웹 UI의 "Rescan content folder"를 앱에서 누른다 | **채택.** 웹 UI를 열지 않고 앱만으로 "파일 넣기 → 스캔 → 바로 읽기"가 완결됨 |
| (b) 미태그 작품 메타데이터 플러그인 일괄 실행 | 새로 들어온 작품에 태그가 없어 검색이 안 됨. 웹 UI "Batch tagging" | **채택(같은 화면).** (a) 직후 가장 많이 하는 일 |
| (c) 썸네일 재생성 / 검색 캐시 비우기 | 표지가 비어 보이거나 검색 결과가 묵을 때 | **채택(부가 동작, 비용 낮음)** |
| (d) 앱 쪽 "정밀 스캔"(모든 작품의 페이지 수·깨진 파일 점검) | `/files`를 전부 호출해야 해 서버·네트워크 부담 큼 | 보류(P3). 서버가 이미 `pagecount`를 관리 |
| (e) 페이지 치수 사전 스캔 | 양면·웹툰 판별 선계산 | 보류. 지금은 읽을 때 계산(`page_info`)으로 충분 |
| (f) DB 정리(`POST /api/database/clean`, 없어진 파일 항목 제거) | 파괴적(메타데이터 손실) | 보류(P2). v1에는 넣지 않음 |

**결정: 설정 → 서버 → "서버 스캔·정리" 화면 하나에 (a)(b)(c)를 둔다.** 모두 서버 쪽 작업이며 앱은 트리거·진행 표시만 한다.

## 2. 다각도 검토
- **권한**: `GET /api/shinobu`, `POST /api/shinobu/rescan|restart`, `GET /api/plugins/{type}`, `POST /api/plugins/queue`, `DELETE /api/search/cache`는 🔑(API 키 필수).
  `POST /api/regen_thumbs`, `GET /api/archives/untagged`는 공개지만 No-Fun 모드면 키 필요. → API 키가 없으면 화면은 열리되 동작 버튼은 비활성 + "설정 → 서버 → API 키" 안내.
- **서버 버전 차이**: 구서버는 `/api/shinobu` 404, `/plugins/queue` 없음(`/plugins/use` 동기만) → 404/405는 "이 서버 버전은 지원하지 않음"으로 표시하고 나머지 동작은 계속.
- **부하·안전**: 재스캔은 filemap 초기화 + Shinobu 재시작이라 NAS 디스크를 한 번 전부 읽는다(수천 권이면 수 분). 플러그인 일괄 실행은 외부 사이트 조회·로그인(쿠키는 서버 설정)이 걸려 있고 실패할 수 있다. → **모든 쓰기 동작은 확인 다이얼로그 + 예상 영향 문장**, 자동 실행·예약 없음.
- **진행 표시의 한계**: Minion 작업은 ID 단위로만 조회된다(전체 목록 API 없음). 앱이 만든 작업 ID만 추적한다. 재스캔은 작업 ID를 주지 않으므로 `GET /api/info`의 `total_archives` 변화와 `newonly` 검색 수로 "+N권"을 보여준다.
- **앱 수명**: 화면을 나가도 진행 상태는 유지되어야 한다(사용자가 그동안 읽을 수 있음) → 상태 홀더를 `AppGraph`에 두고(`ServerScanController`), **폴링은 화면이 보일 때만**(`LaunchedEffect`/`DisposableEffect`), 돌아오면 이어서 조회. 프로세스가 죽으면 추적 중이던 작업 ID는 잃어도 된다(서버 작업은 계속됨; 화면에 "앱 재시작으로 추적이 끊겼습니다" 안내).
- **동기화·백업**: 영향 없음(서버 작업). 로컬 캐시: 재스캔 후 썸네일 URL은 그대로이므로 비울 필요 없음. 썸네일 재생성(force)을 했으면 Coil 메모리 캐시만 비운다(디스크는 URL이 같아 묵은 표지가 남을 수 있음 → "표지가 안 바뀌면 설정 → 캐시 비우기" 안내 한 줄).
- **서재 연계**: 재스캔으로 늘어난 작품을 바로 보도록 "신규 보기" → 서재를 `newOnly=true`로 연다. 현재 `graph.pendingLibrarySearch`(문자열)만 있으므로 `pendingLibraryRequest: MutableStateFlow<LibraryRequest?>`(`Search(text)` | `Filter(newOnly=true)`)로 일반화한다.
- **입력 장치**: 버튼·다이얼로그만이라 Rii/키보드 추가 매핑 불필요.

## 3. UX 흐름 (화면 `ServerScanScreen`, 라우트 `ServerScanRoute`)
```
서버 스캔·정리                                  ← TopAppBar, 뒤로
┌ 서버 ──────────────────────────────────────┐
│ LANraragi 0.9.30 · 아카이브 1,234권            │
│ 파일 감시자(Shinobu): 실행 중 (PID 1727)  [재시작]│  ← GET /api/shinobu, 404면 "확인 불가(구서버)"
└────────────────────────────────────────────┘
[ 콘텐츠 폴더 재스캔 ]  설명: NAS의 콘텐츠 폴더를 처음부터 다시 훑어 새 파일을 등록합니다. 작품 수에 따라 몇 분 걸릴 수 있습니다.
   진행: "재스캔 요청됨 · 1,234 → 1,241권 (+7) · 확인 중…"  [신규 보기]
[ 미태그 작품 태깅 ]  "미태그 36권"  플러그인 선택(드롭다운: GET /api/plugins/metadata) → [실행]
   진행: "12 / 36 완료 · 실패 2"  (완료 후) [미태그 다시 세기]
[ 썸네일 재생성 ]  (없는 것만 / 전부)  → 진행: Minion 작업 상태
[ 검색 캐시 비우기 ]
```
- 각 쓰기 버튼: `AlertDialog`(제목·영향·취소/실행). 실행 중 같은 동작 버튼은 비활성.
- 결과·오류는 카드 안 한 줄 + 스낵바. 401 → 기존 `userMessage()`의 API 키 안내.
- 진입점: 설정 → 서버 섹션 `ListItem("서버 스캔·정리", "콘텐츠 폴더 재스캔 · 미태그 태깅 · 썸네일")`. 서재의 빈 결과 화면(필터 없음, 0권)에 "서버 스캔·정리 열기" 텍스트 버튼.

## 4. 데이터 · API (openapi.yaml dev 기준, 구현 전 `in: query/form` 재확인)
| 동작 | 호출 | 응답 |
|---|---|---|
| 감시자 상태 | `GET /api/shinobu` 🔑 | `{is_alive: 0/1, pid}` (불리언 관대 파싱) |
| 재스캔 | `POST /api/shinobu/rescan` 🔑 | `{success, new_pid}` |
| 재시작 | `POST /api/shinobu/restart` 🔑 | `{success}` |
| 작품 수 | `GET /api/info` | `total_archives` |
| 신규 수 | `GET /api/search?newonly=true&start=0` | `recordsFiltered` |
| 미태그 | `GET /api/archives/untagged` | `[arcid…]` |
| 플러그인 목록 | `GET /api/plugins/metadata` 🔑 | `[{namespace, name, description, …}]` (필드는 관대 파싱, 모르는 키 무시) |
| 태깅 큐 | `POST /api/plugins/queue?plugin={ns}&id={arcid}&priority=0` 🔑 | `{job}` |
| 작업 상태 | `GET /api/minion/{job}` | `{state: inactive/active/finished/failed, error}` |
| 썸네일 재생성 | `POST /api/regen_thumbs?force=false|true` | `{job}` |
| 검색 캐시 | `DELETE /api/search/cache` 🔑 | `{success}` |

`LrrApi`에 추가: `shinobuStatus()`, `shinobuRescan()`, `shinobuRestart()`, `untaggedIds()`, `metadataPlugins()`, `queuePlugin(ns, arcid)`,
`regenThumbnails(force)`, `clearSearchCache()`, `newCount()`(기존 `search` 재사용). 모델: `ShinobuStatus`, `PluginInfo`(Lenient 직렬화기 필수).

### 상태 홀더 `data/ServerScanController`(AppGraph 보유, 화면 VM은 얇게)
```
ScanState(
  info: ServerInfo?, shinobu: ShinobuStatus? | Unsupported | Unknown,
  rescan: Idle | Requested(startedAt, before: Int, latest: Int, newCount: Int) | Done(before, after) | Failed(msg),
  tagging: Idle | Counting | Ready(untagged: Int, plugins: List<PluginInfo>) | Running(total, done, failed, jobs: Map<arcid, jobId>) | Done | Failed,
  thumbs: Idle | Running(jobId, state) | Done | Failed,
  cache: Idle | Done | Failed,
  trackingLost: Boolean  // 프로세스 재시작 후 Running이었던 기억 없음 → 안내용
)
```
- 폴링: 화면이 보일 때만 `while(isActive)` 루프, 간격 3초(재스캔 작품 수), 2초(Minion 작업). 재스캔은 `total_archives`가 3회 연속 같으면 `Done`. 상한 10분.
- 태깅 큐잉은 순차 `POST`(서버가 처리 순서 관리), 사용자가 "중지"하면 남은 큐잉만 멈춤(이미 큐된 작업은 서버에서 계속 — 안내 문구).
- 미태그가 300권 초과면 확인 다이얼로그에 "N권, 수십 분 걸릴 수 있음" 경고.

## 5. 구현 지시 (파일 단위)
1. `data/api/Models.kt`: `ShinobuStatus(is_alive: Boolean, pid: Int)`, `PluginInfo(namespace, name, description, author, version, type)` — 모두 Lenient.
   `data/api/LrrApi.kt`: §4 메서드. 404/405 → `LrrException.HttpError`를 그대로 두고 컨트롤러가 `Unsupported`로 해석.
2. `data/ServerScanController.kt`(신규, 순수 Kotlin + 코루틴, Android 의존 없음 → JVM 테스트 가능). `AppGraph.serverScan`.
3. `ui/settings/ServerScanScreen.kt`(신규) + 얇은 `ServerScanViewModel`(deps: controller, settings). `ui/AppRoot.kt`에 `@Serializable object ServerScanRoute`.
4. `ui/settings/SettingsScreen.kt`: 서버 섹션에 진입 행(`onOpenServerScan` 콜백, `CategoryOrderRoute` 진입 방식과 동일).
5. `AppGraph.pendingLibrarySearch` → `pendingLibraryRequest`(sealed `LibraryRequest`). `LibraryScreen`/`HomeScreen`/상세의 태그 탭 호출부 갱신.
   `LibraryViewModel.applyRequest(req)`: `Search`는 기존 `searchTag`, `Filter`는 `setQuery(query.copy(newOnly = true))`.
6. 서재 빈 결과(필터 없음, 0권) 문구 아래 "서버 스캔·정리 열기" 버튼(`onOpenServerScan` 콜백 전달).
7. `scripts/smoke/mock_lrr.py`: 위 엔드포인트의 모의 응답 추가(재스캔 요청 후 `total_archives`가 2회 폴링 뒤 +3 증가, minion 작업은 2회 조회 뒤 finished, 1건은 failed).
   `scripts/smoke/smoke_scan.py` 시나리오(화면 열기 → 재스캔 → 신규 보기 → 태깅 실행 → 완료 확인) — 에뮬레이터는 사용자가 로컬에서 돌림.

## 6. 테스트 (JVM)
- `ServerScanControllerTest`(MockWebServer): (a) 키 없음 → 동작 불가 상태, (b) `/api/shinobu` 404 → `Unsupported`, 나머지 동작 가능,
  (c) 재스캔: info 1234 → 1241 → 1241 → 1241로 `Done(before=1234, after=1241)`, (d) 태깅: untagged 3 → queue 3회 → minion finished/finished/failed → `Done(done=2, failed=1)`,
  (e) 폴링 루프가 scope 취소로 깨끗이 끝남(`CancellationException` 재던지기), (f) 플러그인 목록 응답에 모르는 필드가 있어도 파싱.
- `LibraryViewModelTest`: `applyRequest(Filter(newOnly))`.

## 7. 문서 갱신 (같은 커밋)
- `docs/DESIGN.md §4` API 표에 §4의 행 추가, §5b 아래 "§5c. 서버 스캔·정리" 요약.
- `docs/BACKLOG.md`: "세션 6 추가(2026-12-16)"에 이 기능 ✅ + 보류 (d)(e)(f) 항목 기록.
- `docs/TEST_CHECKLIST.md §9k`: 실서버에서 재스캔(+N 확인), 태깅 1~2권, 썸네일 재생성(없는 것만), 검색 캐시, API 키 없는 상태, 구서버(가능하면).
- `docs/PROGRESS.md`: v0.1.11 후보. `README.md` 기능 표에 한 줄.
- `docs/TROUBLESHOOTING.md`: 구현 중 확인한 API 실제 동작(쿼리/폼, 응답 형태) — "§J. 서버 스캔 API 실측" 절.

## 8. 수용 기준
- [ ] API 키 없이: 화면 열림, 상태는 보이고(공개 항목) 쓰기 버튼 비활성 + 안내.
- [ ] 재스캔 실행 → 확인 다이얼로그 → "요청됨" → 작품 수 변화 표시 → `Done` → "신규 보기"가 `newOnly` 서재를 연다.
- [ ] 미태그 N권 표시 → 플러그인 선택 → 실행 → N/M 진행 → 완료 요약. 중지 버튼은 남은 큐잉만 멈춤.
- [ ] 썸네일 재생성(없는 것만) → Minion 작업 완료 표시. 검색 캐시 비우기 → 성공 스낵바.
- [ ] 화면을 나갔다 돌아와도 진행 상태 유지(폴링은 화면 표시 중에만: 로그로 확인).
- [ ] 404 서버(`/api/shinobu` 없음) 모의 응답에서 나머지 동작 가능. 401은 API 키 안내.
- [ ] CI·Security Scan 녹색, Lint 0 errors. 새 ViewModel 생성자 실행 테스트 존재(§I-1 규칙).

## 9. 위험 · 보류
- 재스캔 완료 판정(작품 수 3회 동일)은 근사치다. 큰 서버에서 "확인 중…"이 오래 갈 수 있어 상한 10분 후 "서버에서 계속 진행 중일 수 있음"으로 마무리.
- 플러그인마다 one-shot 인자(`arg`)가 필요한 것이 있다(예: URL 지정). v1은 인자 없이 실행하고, 플러그인 설명에 인자 필요가 보이면 비활성. 인자 입력은 P2.
- 보류: DB 정리(`/api/database/clean`), 앱 쪽 정밀 스캔, 페이지 치수 사전 스캔(§1 표).

## 10. 구현 메모 (구현 에이전트, 2026-12-16) — 설계와 달라진 점과 이유
API는 LANraragi `dev`의 `tools/openapi.yaml`·`Controller/Api/{Other,Minion,Shinobu}.pm`·`Utils/Minion.pm`·`Controller/Batch.pm`을 읽어 확인했다(TROUBLESHOOTING §J).
- **태깅 결과는 서버가 저장하지 않는다.** `/api/plugins/queue`의 `run_plugin` 작업은 메타데이터를 계산만 하고(`use_plugin`), 웹 UI 일괄 태깅(`Batch.pm`)은
  결과를 따로 `set_tags(append)`/`set_title`/`set_summary`한다. 그래서 앱이 `GET /api/minion/{job}/detail` 🔑로 `result.data.{new_tags,title,summary}`를 읽고,
  새로 읽은 메타데이터에 태그를 **덧붙여** `PUT /api/archives/{id}/metadata`(덮어쓰기 API, 세 값 함께)로 쓴다. 작업 상태는 항상 `finished`이고 성패는 `result.success`.
- 위 이유로 태깅 실행은 화면 표시와 무관하게 `AppGraph.scope`에서 끝까지 돈다(화면을 나가도 저장이 이어짐). 서버에 동시에 맡기는 작업은 3개(창),
  "중지"는 새 작업을 맡기지 않고 이미 맡긴 것만 마저 저장한다. 작업 하나가 5분 넘게 안 끝나면 실패로 센다. 재스캔·썸네일 상태 폴링은 설계대로 화면이 STARTED일 때만(`repeatOnLifecycle`).
- `POST /api/regen_thumbs`도 🔑(openapi `security: api_key`). 모든 쓰기 동작이 API 키 필요.
- 재스캔 완료 판정: 작품 수가 바뀐 뒤 3회 연속 같으면 완료, 한 번도 안 바뀌면 10회(약 30초) 같을 때 "새 작품 없음"으로 완료, 상한 10분(`timedOut`).
  변경 이유: 재스캔 시작이 늦으면 "3회 동일"만으로는 +0으로 일찍 끝나 버린다.
- `trackingLost`(프로세스 재시작 후 안내)는 구현하지 않았다. 변경 이유: 상태를 디스크에 남겨야 하는데 얻는 것이 안내 한 줄뿐이다. 재시작 뒤에는 빈 상태로 보이고 서버 작업은 계속된다.
- `LibraryRequest.Filter(newOnly)` 대신 `LibraryRequest.NewOnly`: 검색어·다른 필터를 비우고 정렬은 유지하며 **항상 보기 스택에 push**(뒤로 가기로 직전 보기 복귀).
  변경 이유: 검색 중인 상태에 `newOnly`만 더하면 방금 들어온 작품이 안 보일 수 있다.
- `oneshot_arg`가 있는 플러그인도 비활성하지 않는다(LANraragi에서 이 인자는 선택). 인자 없이 실행한다는 안내 한 줄을 보인다. 인자 입력은 여전히 P2.
- 상태 클래스 이름: `Watcher`(Unknown/Unsupported/Status/Failed), `Rescan`, `TagRun`, `JobOp`(썸네일·캐시 공용).

### 10a. 검토 반영 (2026-12-16, 코드 검토 13건 중 해당분)
- `queuePlugin`은 `send()`를 `runCatching` 밖에서 부른다 → 404/405는 `taggingSupported=false`로 **즉시 중단**, 401은 API 키 안내로 중단, 취소는 그대로 전파.
- 태깅 실패 폭주 방지: 401이면 바로, 그 밖의 큐 요청 실패가 **연속 3번**이면 실행을 끝낸다(`TagRun.aborted`). 아직 맡기지 않은 작품은 실패로 세지 않는다.
- 서버 바뀜: 시작 때 서버 주소를 기억해 바뀌면 중단, 결과는 `task == "run_plugin"`이고 `args[1] == arcid`일 때만 저장(작업 ID는 서버마다 다름).
  설정의 서버 주소·API 키가 바뀌면 컨트롤러가 태깅을 취소하고 상태를 `ScanState()`로 비운다. 미태그 수를 못 읽으면 옛 목록을 버린다.
- 빈 요약("" 또는 공백)은 기존 요약을 지우지 않는다. **남는 틈:** 메타데이터를 읽고 `PUT`하기까지 한 번의 왕복 동안 다른 곳(웹 UI·다른 기기)에서 바꾼 값은
  덮어써질 수 있다. 덮어쓰기 API라 피할 수 없고, 창을 짧게(읽은 직후 바로 씀) 유지하는 것으로 줄인다.
- 재스캔 상한 10분은 **폴링한 시간**만 센다(`Requested.polledMs`). 화면을 오래 떠났다 돌아와도 바로 "시간 초과"로 끝나지 않고, 완료 판정을 먼저 본다.
- 썸네일 완료 시 메모리 캐시 비우기는 완료 한 번에 한 번(`takeThumbsDone`). 스낵바 문구는 `finally`에서 소비(화면을 나갔다 와도 다시 안 뜸).
