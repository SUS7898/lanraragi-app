# 트러블슈팅 기록 (TROUBLESHOOTING)

> 형식: **증상 → 원인 → 해결/회피 → 재발 방지**. 새 문제를 풀면 즉시 추가한다.
> 섹션 A: 앱/사용자 문제, B: 개발 환경(클라우드 세션), C: 빌드/CI, D: 라이브러리 API 함정.

## A. 앱 / LANraragi 관련

### A-1. Mihon LANraragi 확장 `NumberFormatException: For input string: ""`
- 원인: 확장이 `date_added` 태그 값을 `toLong()`으로 바로 변환. 값이 빈 아카이브(`date_added:`)에서 크래시.
  `pagecount`/`progress`가 `""`/문자열인 경우도 동일 계열.
- 해결: 이 앱은 `LenientIntSerializer` 등으로 모든 숫자/불리언을 관대하게 파싱, `toLongOrNull()` 사용,
  목록은 항목별 개별 디코딩(`LrrApi.decodeArchives`)으로 깨진 항목만 건너뜀(`SearchPage.skipped`).
- 재발 방지: 새 모델 필드는 반드시 Lenient 직렬화기 사용. 테스트 `ModelsParsingTest`.

### A-2. 리버스 프록시 서브패스(`https://nas/lrr`)에서 페이지 URL 404
- 원인: `/files` 응답 경로가 `/lrr/api/...`처럼 서브패스를 포함 → 베이스 URL에 그대로 붙이면 `/lrr/lrr/api/...`.
- 해결: `LrrUrls.resolvePageUrl`이 베이스의 경로 접두사를 제거 후 다시 붙임. 테스트 `LrrUrlsTest`.

### A-3. 구버전 서버에서 `/files`가 `{job, pages: []}` 반환
- 해결: `ReaderViewModel.waitForExtraction`이 `/api/minion/{job}`을 1초 간격 폴링(최대 90초), 중간중간 `/files` 재조회.

### A-4. 서버 측 진행률 추적이 꺼진 서버에서 `PUT progress`가 오류
- 해결: `/api/info`의 `server_tracks_progress`를 확인해 꺼져 있으면 호출하지 않음. 로컬 기록은 항상 저장.

### A-5. 설치 시 "출처를 알 수 없는 앱" / Play Protect 경고
- 사실: 서명으로 제거 불가(Play 미배포 앱의 정상 동작). 최초 1회 허용 후 앱 내 업데이트로 전환하면
  이후에는 시스템 "업데이트" 확인만 뜨고, 앱이 설치자가 된 뒤(API 31+)에는 확인 없이 설치될 수 있음.
- 체크: 릴리스 키가 바뀌면 "기존 앱과 서명이 달라 설치 불가" → 키스토어를 **절대 분실/변경하지 말 것**.

## B. 개발 환경 — Claude Code 클라우드 세션 (2026-10 기준)

### B-1. 로컬 Gradle 빌드 불가: `dl.google.com` 403 (CONNECT 거부)
- 증상: `gradle wrapper`조차 플러그인 해석 단계에서 실패. `curl https://dl.google.com/...` → 403.
- 원인: 세션 egress 정책이 `dl.google.com` 차단. `maven.google.com`은 `dl.google.com`으로 301 리다이렉트라 동일.
- 시도했으나 실패(반복 금지):
  - Android SDK cmdline-tools 직접 다운로드 → 403.
  - ghcr.io `cirruslabs/android-sdk` 이미지 레이어 → 블롭 호스트 `pkg-containers.githubusercontent.com` 403.
  - Docker Hub `thyrlian/android-sdk` → 블롭은 받아지지만 SDK 플랫폼/빌드툴은 이미지에 없고(cmdline-tools만),
    결정적으로 Google Maven이 막혀 AGP/androidx 아티팩트를 받을 수 없음.
  - Maven 미러(aliyun, huawei, jitpack, jetbrains cache-redirector) → 전부 차단(000).
- 해결: **GitHub Actions를 빌드 환경으로 사용**. push 후 `CI` 워크플로 로그로 검증·수정 반복.
  Gradle wrapper 파일은 빈 임시 디렉터리에서 `gradle wrapper`로 생성해 복사(플러그인 해석 회피).
- 참고: `repo1.maven.org`, `plugins.gradle.org`, `services.gradle.org`, `api.github.com`,
  `raw.githubusercontent.com`, `registry-1.docker.io`는 접근 가능.

### B-2. GitHub API로 다른 공개 저장소(LANraragi, keiyoushi) 조회 시 "not enabled for this session"
- 원인: 세션의 GitHub 접근 범위가 지정 저장소 3개로 제한.
- 회피: `raw.githubusercontent.com` 직접 fetch 또는 `git clone --filter=blob:none --sparse`는 가능.
  LANraragi 소스는 이렇게 받아 `tools/openapi.yaml`, `Controller/Api/*.pm`, `Model/Reader.pm`을 확인했다.

### B-3. GitHub Actions 아티팩트 다운로드 불가 (blob.core.windows.net 403)
- 아티팩트 zip은 `productionresultssa*.blob.core.windows.net`에서 내려받는데 세션 egress 정책이 차단.
- 회피: 결과를 **작업 로그**로 읽는다. mobsfscan은 콘솔에 표를 찍고, Android Lint는 `textReport = true` +
  `textOutput = file("stdout")`로 콘솔 출력하도록 설정함. 로그는 `mcp__github__get_job_logs`(job_id)로 조회.

### B-4. 클라우드 세션에서는 릴리스 태그를 올릴 수 없다 (2026-12-24)
- 증상: `git push origin v0.1.11` → `HTTP 403` (`send-pack: unexpected disconnect`). 브랜치 push는 정상.
- 원인: 세션의 git 프록시가 지정된 작업 브랜치(`claude/lanraragi-android-viewer-0qsn5y`) 외의 ref(태그·main) push를 거부한다.
- 해결: **태그는 사용자가 로컬 PC에서 올린다.** `git fetch origin && git tag vX.Y.Z <검증된 커밋 SHA> && git push origin vX.Y.Z`.
  GitHub API(`POST …/git/refs`)도 같은 프록시가 거부한다(사용자 승인 후 시도, HTTP 403 "Write access to this GitHub API path is not permitted"). 세션은 "검증된 SHA + 모의 실행(run id)"까지 준비해 넘긴다.
  PC가 없을 때: GitHub 웹 → Releases → Draft a new release → 태그 `vX.Y.Z` 새로 만들기, Target을 해당 커밋으로 → Publish(태그 push 이벤트로 Release 워크플로가 돌고 게시 단계가 같은 릴리스에 APK를 붙인다 — **v0.1.11에서 동작 확인**, run 51488914415. Target을 `main`으로 두면 옛 코드가 릴리스되니 반드시 작업 브랜치/검증 커밋으로. Immutable releases를 켰다면 쓰지 말 것).

## C. 빌드 / CI

### C-1. 첫 CI 실행 (커밋 40fdd7a, 2026-10-07)
- `Unit tests` 단계 성공 = 메인/테스트 Kotlin 컴파일 통과, 테스트 전부 통과. (이후 단계는 두 번째 push로 취소됨)
- 사전 리뷰에서 고친 것: minSdk 28(NewApi), okio `request(Long)`, 컴포저블 슬롯 추론 → 커밋 cb1faa5.

### C-2. `aquasecurity/trivy-action` 태그는 `v` 접두사 (`@v0.36.0`), `skip-setup-trivy` 입력은 v0.29.0+
- `0.28.0`(v 없음)은 raw.githubusercontent.com에서 404, `v0.28.0`은 존재. 0.28.0에는 `skip-setup-trivy` 입력이 없어
  경고 발생 → `v0.36.0`으로 고정(2026-10 기준 확인된 최신 태그). 액션 입력 이름은 각 저장소의 `action.yml`을
  raw로 받아 확인할 수 있다(API는 세션 범위 밖이라 차단).
- 확인한 입력: setup-android v3 `packages`, `accept-android-sdk-licenses`; mobsfscan CLI `--sarif --json -o`;
  softprops/action-gh-release v2 `make_latest`, `generate_release_notes`, `fail_on_unmatched_files`.

### C-3. Trivy 게이트 실패: `io.netty:*` CRITICAL/HIGH (커밋 96b5e8a)
- 증상: Security Scan의 Trivy 작업이 `io.netty:netty-handler 4.1.110.Final` 등 CRITICAL/HIGH로 실패. CI 자체는 성공.
- 원인: `lockAllConfigurations()` + 모든 resolvable 구성을 resolve → `gradle.lockfile`에 AGP/Gradle **빌드 도구**
  의존성(netty, protobuf, grpc…)까지 기록됨. 이것들은 APK에 포함되지 않는데 Trivy는 구분하지 못함.
- 해결: 잠금 태스크를 `lockReleaseDependencies`로 바꿔 `releaseRuntimeClasspath`/`releaseCompileClasspath`만 resolve.
  → lockfile = 실제 배포되는 의존성 그래프. 빌드 도구(AGP) 취약점은 Dependabot의 AGP 업데이트 PR로 관리.
- 재발 방지: 새 구성(configuration)을 스캔 대상에 넣을 때는 "기기에 올라가는 것인지" 먼저 확인.

### C-4. 두 번째 CI 실행 (커밋 96b5e8a): 성공
- Unit tests · Android Lint(debug) · assembleDebug 모두 통과. Security Scan: CodeQL·Android Lint(release)·gitleaks·mobsfscan 통과, Trivy만 C-3로 실패.

### C-5. 세 번째 실행 (커밋 a4412e2): CI·Security Scan 전부 성공
- Trivy 범위를 배포 의존성으로 좁힌 뒤 게이트 통과. 이 시점의 상태가 "릴리스 가능" 기준선.

### C-6. mobsfscan 결과 (run 37569641741) 와 조치
- ERROR `android_task_hijacking1/2`: `launchMode="singleTask"` → StrandHogg 류 태스크 하이재킹 경고.
  **조치**: launchMode 제거(기본 standard) + `android:taskAffinity=""` (커밋 참조).
- ERROR `android_manifest_base_config_cleartext`, `..._trust_user_certs`: NAS 시나리오상 의도된 설계 → `.mobsf`에서
  ignore + SECURITY.md "수용한 위험"에 근거 기록.
- INFO 6건(인증서 투명성, 루트 탐지, SSL 피닝, 탭재킹, 스크린샷 방지, SafetyNet): 개인용 뷰어에 해당 없음.
- 참고: mobsfscan 결과는 아티팩트 대신 **작업 로그**(job id)에서 RULE ID/SEVERITY 표를 파싱해 읽었다(B-3).

### C-7. 네 번째 실행 (커밋 53e882a): CI·Security Scan 전부 성공, 컴파일 경고 정리
- 경고: `Icons.Filled.Sort`/`MenuBook` deprecated → `Icons.AutoMirrored.Filled.*`; Coil `diskCache.size/clear()`는
  `@OptIn(ExperimentalCoilApi::class)` 필요. 모두 정리.
- Lint 텍스트 리포트: `textOutput = file("stdout")`는 `app/stdout` **파일**로 써진다(프로젝트 상대경로로 해석).
  콘솔 출력은 `textOutput = File("stdout")`(java.io.File, 경로 문자열이 정확히 "stdout")이어야 한다.

### C-8. mobsfscan `.mobsf` 무시 설정이 적용되지 않음 / `task_hijacking2` 오탐
- 증상: `.mobsf`를 저장소 루트에 두었는데 CI에서 여전히 cleartext/user-certs ERROR. `task_hijacking1`은 사라졌으나 `2`는 남음.
- 원인 1: mobsfscan은 **스캔 대상 경로**(`app/src/main`)에서 `.mobsf`를 찾는다 → `-c .mobsf`로 명시해야 함.
- 원인 2: `manifest.py` `TaskHijackingChecks`가 `<uses-sdk>`가 없으면 targetSdk=26으로 가정 → `targetSdk < 29 && exported`로 오탐.
  AGP가 Gradle의 targetSdk 35를 병합하므로 소스 매니페스트에는 `<uses-sdk>`가 없다.
- 해결: 워크플로에 `-c .mobsf` 추가, `.mobsf`에 `android_task_hijacking2` 무시(근거 주석). 로컬 검증은
  `python3 -m venv v && v/bin/pip install mobsfscan && v/bin/mobsfscan -c .mobsf --json -o out.json app/src/main`
  (pypi는 세션에서 접근 가능 → **mobsfscan은 로컬에서 돌릴 수 있는 유일한 검사기**).

### C-9. Android Lint(release) 결과: 0 errors / 19 warnings (run 37571175711) 와 정리
- 고친 것: `ObsoleteSdkInt`(mipmap-anydpi-v26 → mipmap-anydpi), `DataExtractionRules`(`data_extraction_rules.xml` 추가),
  `ModifierParameter`(LoadingView 파라미터 순서), `UseKtx`(`toUri()`, `toDrawable()`).
- 의도적으로 둔 것: `InsecureBaseConfiguration`/`AcceptsUserCertificates`(수용 위험, XML에 `tools:ignore` + 주석),
  `GradleDependency`/`AndroidGradlePluginVersion`(버전 핀 정책, Dependabot PR로 관리), `OldTargetApi`(compileSdk 35 핀),
  `UnusedAttribute enableOnBackInvokedCallback`(API 33+에서만 의미, 무해).
- Lint 결과는 이제 작업 로그에 텍스트로 출력된다(`textOutput = File("stdout")`).
- 추가(구조 개편 후 16 warnings): `DataExtractionRules`가 "minSdk 28이면 `fullBackupContent`도 지정" → `xml/backup_rules.xml` 추가.
  남은 경고는 전부 의도된 것(버전 핀, OldTargetApi, enableOnBackInvokedCallback).

### C-10. 첫 Release 실행 (v0.1.0): `Verify APK signature` 단계 실패 — "v2 scheme: false"
- 증상: 서명 빌드까지 성공했는데 `apksigner verify --verbose` 결과가 `v2: false, v3: true`라 워크플로의 v2 `true` grep에서 실패.
- 원인: apksigner는 APK의 minSdk(28)부터 검증하는데, v3 서명이 있으면 API 28 이상 전 구간이 v3로 검증되므로 **v2는 검사하지
  않고 false로 출력**한다(v2는 API 24~27에서만 필요). `enableV2Signing = true`로 v2 블록은 들어 있지만 결과에는 드러나지 않는다.
- 해결: 워크플로 검증을 v3 `true`만 요구하도록 수정. minSdk를 24 이하로 낮추면 그때 v2 검사를 되살린다.
- 참고: 그 전 실행(37617782057)은 Secrets 4개 중 비밀번호 2개가 미등록이라 `Check signing secrets`에서 멈춤 — `gh secret list`로 4개 확인.
- 수동 재실행(`workflow_dispatch`)은 **기본 브랜치의 워크플로 파일**이 있어야 등록된다. `main`이 초기 커밋뿐이라 422가 났고,
  작업 브랜치를 `main`으로 fast-forward한 뒤에야 `gh workflow run Release -f tag=v0.1.0`이 가능해졌다(Security Scan 주간 예약도 동일).

### C-11. 컴파일 오류 `Unresolved reference 'n점'` — 한글이 붙은 문자열 템플릿
- 원인: Kotlin 식별자는 유니코드 문자를 허용하므로 `"$n점"`은 변수 `n점`을 찾는다. 한글(및 다른 비ASCII 문자)이 바로 뒤에 오면 반드시 `"${n}점"`.
- 재발 방지: 한국어 UI 문자열에서 템플릿 뒤에 글자가 붙으면 항상 중괄호를 쓴다.

### C-12. Lint `RestrictedApi`: `ComponentActivity.dispatchKeyEvent`
- androidx.core의 `ComponentActivity`가 플랫폼 `Activity.dispatchKeyEvent`를 재정의하며 `@RestrictTo`를 붙여 둬서, 앱이 재정의하면 오류로 잡힌다.
  플랫폼 공개 API의 재정의라 실제 제약이 아님 → `@SuppressLint("RestrictedApi")` + 이유 주석(MainActivity).

## E. 구조 개편(세션 1 후반) 시 확인한 사항 — Room · Coil 3 · 타입 안전 내비게이션

### E-1. 왜 "전면 개편"이 아니라 "선택적 조기 교체"인가 (결정 기록)
- 단일 모듈 + MVVM + 수동 DI는 이 규모에 적절. 갈아엎으면 비용만 든다.
- 나중에 바꾸면 비싼 것만 지금 교체: ① 기록 저장소 JSON → **Room**, 키 `(serverId, arcid)`; ② **Coil 2 → 3**;
  ③ 문자열 라우트 → **타입 안전 라우트**; ④ ViewModel 의존성 축소; ⑤ 리더 파일 분리.
- 보류: Hilt/Koin, 멀티모듈, strings.xml 분리(BACKLOG P3).

### E-2. KSP 플러그인은 `com.google.*`이지만 google() 저장소에 없다
- `settings.gradle.kts`의 `pluginManagement { google { content { includeGroupByRegex("com\\.google.*") } } }`가 있으면
  Gradle이 KSP(`com.google.devtools.ksp`)를 google()에서만 찾다가 실패한다. → 플러그인 저장소의 content filter 제거.
- KSP 버전은 Kotlin 버전과 접두사가 정확히 같아야 함(`2.1.21-2.0.1`). Maven Central
  `com/google/devtools/ksp/symbol-processing-gradle-plugin/maven-metadata.xml`로 존재 확인.

### E-3. Room 스키마 JSON은 CI가 커밋하지 않는다
- `room { schemaDirectory("$projectDir/schemas") }` + `exportSchema = true`. 스키마 파일은 빌드 산출물이라 **로컬 빌드 후
  `app/schemas/**`를 커밋**해야 다음 버전에서 AutoMigration을 쓸 수 있다. 커밋 전까지는 수동 `Migration`으로 처리.
- `.gitignore`는 `app/schemas`를 제외하지 않는다(확인).

### E-4. Coil 2 → 3 API 차이 (이 코드베이스에서 실제로 바꾼 것)
- 패키지 `coil.*` → `coil3.*`. `Application : ImageLoaderFactory` → `SingletonImageLoader.Factory` (`newImageLoader(PlatformContext)`).
- 네트워크: `ImageLoader.Builder.okHttpClient(...)` 없음 → `.components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }`
  (`coil-network-okhttp` 의존성 필요).
- `respectCacheHeaders(false)` 없음 → Coil 3 기본이 캐시 헤더 무시(원하는 동작). 헤더 존중은 `coil-network-cache-control`.
- `DiskCache.Builder().directory(okio.Path)` → `File.toOkioPath()`; `MemoryCache.Builder().maxSizePercent(context, 0.25)`(context 인자 이동).
- `crossfade(false)`는 `coil3.request.crossfade` **확장 함수** import 필요.
- `ImageRequest.Builder.setParameter` 없음 → `memoryCacheKeyExtra("retry", "n")`. `listener(onError=…)` 람다 오버로드 대신
  `object : ImageRequest.Listener` 구현으로 안전하게.
- `Decoder.Factory.create(result: SourceFetchResult, options, imageLoader)`; `DecodeResult(image = drawable.asImage(), isSampled)`
  (`coil3.asImage`).
- 어노테이션 `coil3.annotation.ExperimentalCoilApi`. telephoto는 `me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage`.

### E-5. 타입 안전 내비게이션
- `@Serializable object/data class` 라우트 + `composable<T>`, `entry.toRoute<T>()`, `navigate(Route(...))`,
  `popUpTo<T>`, `popBackStack<T>(inclusive=false)`. R8: 라우트 클래스의 serializer는 기존 `**$$serializer`/`Companion` keep 규칙에 포함됨.

## D. 라이브러리 API 함정 (컴파일 전 확인한 가정)
- **minSdk는 28**: 업데이트 검증에 쓰는 `PackageInfo.signingInfo`, `longVersionCode`, `GET_SIGNING_CERTIFICATES`가
  API 28. minSdk 26이면 Lint `NewApi` 오류로 CI 실패. (Galaxy 2018년 이후 기기 모두 해당)
- okio `BufferedSource.request(Long)` — Int 리터럴 넘기면 컴파일 오류. 체크섬 파일은 `body.string()`으로 단순화.
- 컴포저블 슬롯 `supportingContent = subtitle?.let { { Text(it) } }`는 람다 타입 추론이 불안정 →
  `if (subtitle != null) { { Text(subtitle) } } else null` 형태 사용.
- kotlinx.serialization 1.8.1: `Json.decodeFromString<T>(string)`/`encodeToString<T>`는 **reified 멤버**(import 불필요),
  `Json.decodeFromJsonElement<T>`는 `kotlinx.serialization.json` 패키지의 **확장 함수**(import 필요). 소스 jar로 확인함.
- Material3 `PullToRefreshBox`는 1.3.0+ (BOM 2025.06.01 → material3 1.3.2) ✔.
- `LocalLifecycleOwner`는 `androidx.lifecycle.compose`에서 import (ui.platform 버전은 deprecated).
- `Modifier.transformable(state, canPan = {...})` 오버로드로 LazyColumn 세로 스크롤과 충돌 완화.
- Coil 2 `Decoder.Factory.create(result, options, imageLoader)`; 프리페치용 `DiskOnlyDecoder`는 `result.source.close()`.
- telephoto `ZoomableAsyncImage(model, contentDescription, modifier, state, contentScale, onClick)`;
  로딩 표시는 `ZoomableImageState.isImageDisplayed`.
- `PendingIntent.FLAG_MUTABLE`은 API 31+에서만 OR 할 것(설치 결과 인텐트는 가변이어야 함).
- `PackageManager.getPackageArchiveInfo`/`getPackageInfo`는 API 33+에서 `PackageInfoFlags` 오버로드 사용.

## F. 로컬 PC 개발 환경 (Windows 11, JDK 17 Corretto, Android SDK) — 2026-10-07 세션 2에서 확인

### F-1. AGP가 한글 경로(`C:\Project\개인용\…`)에서 빌드를 거부
- 증상: `Your project path contains non-ASCII characters. … add 'android.overridePathCheck=true'`로 설정 단계에서 실패.
- 원인: AGP의 경로 검사(비ASCII 경로에서 aapt2/NDK 문제가 있었던 이력 때문).
- 해결: 저장소는 그대로 두고 **사용자 전역** `%USERPROFILE%\.gradle\gradle.properties`에 `android.overridePathCheck=true` 추가.
  프로젝트 `gradle.properties`는 건드리지 않는다(CI는 Linux ASCII 경로라 불필요).
- 참고: Git Bash에서 `./gradlew`를 쓰면 한글 폴더명이 경로에서 사라져 `gradle-wrapper.jar`를 못 찾는다(locale 문제).
  Windows에서는 **PowerShell + `.\gradlew.bat`** 를 쓴다.

### F-2. 단위 테스트 전부 `initializationError: ClassNotFoundException` (컴파일은 성공)
- 증상: 테스트 클래스 이름은 나열되는데 워커 JVM이 하나도 로드하지 못함. 디버그 APK는 정상 생성.
- 원인: Gradle이 테스트 워커의 클래스패스를 `@…\.gradle\.tmp\gradle-worker-classpath…txt` **인자 파일**로 넘긴다.
  데몬은 이 파일을 데몬의 기본 문자셋으로 쓰는데, 프로젝트 `gradle.properties`의
  `org.gradle.jvmargs=… -Dfile.encoding=UTF-8` 때문에 UTF-8로 써지고, Java 런처는 인자 파일을 Windows 코드페이지(CP949)로
  읽는다 → 경로의 `개인용`이 깨져 클래스 디렉터리를 못 찾음. 워커 JVM에 `JAVA_TOOL_OPTIONS`로 UTF-8을 줘도 소용없음
  (런처가 인자 파일을 읽는 시점은 JVM 옵션 적용 전). ASCII 정션(`mklink /J`)도 Gradle이 실제 경로로 정규화해 소용없음.
- 해결: 사용자 전역 `%USERPROFILE%\.gradle\gradle.properties`에
  `org.gradle.jvmargs=-Xmx3g -XX:+UseParallelGC` (file.encoding 없이)를 두어 프로젝트 값을 덮어쓴다
  (사용자 홈 > 프로젝트 우선순위). 데몬 문자셋이 CP949가 되어 인자 파일과 런처의 인코딩이 일치한다.
  Kotlin/javac 소스 인코딩은 AGP가 UTF-8로 고정하므로 컴파일에는 영향 없음(23개 테스트 통과로 확인).
- 부작용: 이 설정은 이 PC의 **모든** Gradle 프로젝트 데몬에 적용된다(힙 3GB). 다른 프로젝트가 더 큰 힙을 요구하면 값을 올린다.
- 대안: 저장소를 ASCII 경로(예: `C:\Project\lanraragi-app`)에 두면 F-1·F-2 모두 설정 없이 해결된다.

### F-3. `LrrApiTest`만 `HTTP 500` — MockWebServer URL 호스트가 `display.ad.daum.net`
- 증상: MockWebServer 기반 5개 테스트가 전부 `LrrException$HttpError: HTTP 500`, 모의 서버는 요청을 받은 기록이 없음.
- 원인: `MockWebServer.url()`은 바인딩 주소(127.0.0.1)를 **역조회**한 `canonicalHostName`을 호스트로 쓴다. 이 PC의
  `C:\Windows\System32\drivers\etc\hosts`에 광고 차단용 `127.0.0.1 display.ad.daum.net`이 있어 역조회 결과가 그 도메인이 됨.
  그 호스트로 보낸 요청은 로컬의 다른 응답자(광고 차단기류)가 500으로 끊었다.
- 해결: 테스트가 `server.url()` 대신 `"http://localhost:${server.port}"`를 쓰도록 수정(`LrrApiTest.baseUrl`).
  OkHttp는 `localhost`의 모든 주소(127.0.0.1, ::1)를 순서대로 시도하므로 어느 쪽에 바인딩돼도 동작한다.
- 재발 방지: 새 MockWebServer 테스트에서 `server.url()`/`server.hostName`을 쓰지 않는다.

### F-4. 로컬 빌드 산출물 — Room 스키마
- 로컬 빌드로 `app/schemas/com.sus7898.lrrviewer.data.db.AppDatabase/1.json`이 생성됨(E-3). 첫 릴리스 전에 커밋한다.
- v0.1.1: `category_order` 테이블 추가 → version 2 + `AutoMigration(1→2)`, `2.json`을 같은 커밋에 포함. 테이블 추가만이라 스펙 클래스 불필요.

### F-5. ViewModel 단위 테스트에서 MockWebServer 응답 순서
- `LibraryViewModel`은 init에서 검색·카테고리·북마크 링크·info를 **동시에** 요청하므로 `enqueue` 순서 큐가 어긋난다.
  → `server.dispatcher = object : Dispatcher()`로 경로별 응답을 돌려주고, `Dispatchers.setMain(UnconfinedTestDispatcher())` + `state.first { … }`로 기다린다.
- `Collator.getInstance(Locale.KOREAN)`은 라틴 문자를 한글보다 앞에 둔다(`Apple` < `Vol 2` < `즐겨찾기`). 정렬 테스트 기대값을 그에 맞춘다.

### F-6. 테스트가 `Cannot snapshot …\binary\output.bin: not a regular file`로 실패 — Synology Drive 자리표시 파일
- 증상: 테스트 자체는 통과했는데 `:app:testDebugUnitTest`가 출력 스냅샷 단계에서 실패. 해당 파일 속성이 `ReparsePoint`.
- 원인: `C:\Project\개인용`이 Synology Drive 동기화 폴더라 **빌드 산출물(`app/build`, `.gradle`)까지 올리고, 일부를 온디맨드 자리표시로 바꾼다**
  (2026-10-22 확인 시 `app/build` 아래 2,862개). Gradle은 자리표시를 일반 파일로 읽지 못한다. 메모리의 "덧붙여 쓴 파일이 되돌려짐"과 같은 원인.
- 즉시 해결: 문제 폴더(`app/build/test-results/testDebugUnitTest`)를 지우고 다시 빌드.
- **적용함(2026-10-22)**: 저장소를 `C:\dev\lanraragi-app`(동기화 안 됨, ASCII)으로 새로 clone → 테스트 70개·Lint·APK 통과, `app/build` 자리표시 0개,
  Git Bash `./gradlew`도 동작(F-1·F-2의 한글 경로 문제가 이 경로에선 없음). 예전 폴더는 지우지 않고 남겨 둠(서명 키 `release.jks`가 거기 있음).
- 다른 방법: Synology Drive 클라이언트 → 동기화 작업 → 설정 → **파일 필터/선택적 동기화**에서 `build`, `.gradle` 폴더를 제외하거나,
  저장소를 동기화되지 않는 경로(예: `C:\dev\lanraragi-app`)로 옮긴다(그러면 F-1·F-2 한글 경로 우회도 필요 없어짐). 서명 APK는 CI에서만 만들므로 배포물엔 영향 없음.

### F-7. 이 PC에서 에뮬레이터로 릴리스 APK를 돌릴 때의 함정
- `adb server version (36) doesn't match this client (41); killing`이 반복되고 기기 연결이 끊김: 에뮬레이터가 PATH의 첫 `adb`(Nox `D:\Program Files\Nox\bin`)를 호출해 서버를 죽인다.
  → 에뮬레이터를 켜는 셸의 PATH에서 Nox를 빼고 SDK `platform-tools`를 맨 앞에 두며, `ANDROID_ADB_SERVER_PORT=5099`로 전용 서버를 쓴다.
- qemu가 `0xc0000005`로 갑자기 죽거나 Gradle 데몬이 `Native memory allocation (malloc) failed`와 `hs_err_pid*.log`를 남기고 사라짐: **시스템 커밋 메모리 고갈**.
  이벤트 로그 `Microsoft-Windows-Resource-Exhaustion-Detector` 2004의 시각과 일치한다. 에뮬레이터(약 4.5GB)와 Gradle, 다른 무거운 작업을 동시에 돌리지 않는다.
  빌드는 `"-Dorg.gradle.jvmargs=-Xmx2g -XX:+UseParallelGC" "-Pkotlin.compiler.execution.strategy=in-process"`로 줄일 수 있다.
- PowerShell 5.1은 따옴표 없는 `-PappVersionName=0.1.8`을 `-PappVersionName=0`과 `.1.8`로 쪼갠다(`versionCode is set to 0`). 반드시 `"-PappVersionName=0.1.8"`처럼 묶는다.
- 키보드 없는 태블릿 재현: AVD의 `hw.keyboard=no`만으로는 `AT Translated Set 2 keyboard` 때문에 구성이 계속 `qwerty`다. google_apis 이미지에서 `adb root` 후 `rm /dev/input/event1`로 지우면 `nokeys`가 된다(재부팅하면 복구).
  키보드·마우스 연결은 게스트의 `uinput -`에 JSON으로 가상 장치를 등록해 흉내 낸다. API 34의 `uinput`은 이름(`KEY_A`, `UI_SET_EVBIT`)을 못 읽고 숫자만 받는다.
- 첫 몰입 모드에서 뜨는 "Viewing full screen" 창이 포커스를 가져가 키와 `uiautomator dump`를 전부 가로챈다. `settings put secure immersive_mode_confirmations confirmed`로 미리 끈다.
- `adb shell input mouse scroll`은 `ACTION_SCROLL`을 만들지 않는다. 휠 시험은 `uinput` 가상 마우스의 `REL_WHEEL`로 한다.
- 모의 서버를 3000번에 띄웠는데 요청이 HTML 404로 돌아옴: Steam(`steam.exe -silent`)이 `127.0.0.1:3000`을 잡고 있었다. 더 구체적인 바인딩이 이겨 `0.0.0.0:3000`의 모의 서버는 요청을 하나도 못 받는다(에뮬레이터의 `10.0.2.2`도 호스트 루프백이라 마찬가지). 기본 포트를 39300으로 바꿨다(`LRR_MOCK_PORT`).
- 양면 페이지 번호로 시험할 때 상세 화면의 "진행률 12 / 40"을 리더의 페이지 번호로 착각하지 말 것. 이 절차들은 `scripts/smoke`에 들어 있다.
- 웹툰에서 깨진 쪽의 "다시 시도"를 스와이프로 찾으면 못 찾음(`webtoon_retry`가 0개로 실패, 앱은 정상): 크기를 모르는 줄은 0.7 비율(가로 2560이면 높이 3657)이고 버튼은 그 가운데라, 줄 위쪽이 화면 위에 붙어 있으면 화면(1600) 밖이다.
  빠른 스와이프는 매번 거의 정확히 한 줄씩 넘어가 버튼이 보이는 위치를 한 번도 지나지 않았다. 웹툰 시험은 키(화면의 0.9배씩, 버튼이 보이는 구간 약 1680보다 짧음)로 넘긴다.
- `user_rotation` 값은 기기의 자연 방향 기준이다. 가로가 자연인 태블릿에서 1은 세로지만, `phone()`의 1080×2340 덮어쓰기에서는 1이 가로라 양면이 켜진다(`rotate`의 "세로에서 키 한 번에 한 장"이 2→4로 실패, 앱은 정상). 세로가 필요하면 화면 크기를 보고 회전값을 고른다.

## I. 앱이 실행 중에 종료되거나 리더에서 나가지는 문제 (v0.1.8~)

### I-1. v0.1.7에서 리더를 열면 앱이 바로 종료됨 (CRITICAL, v0.1.8에서 수정)
- 증상: v0.1.7에서 작품을 열면 어떤 기기든 즉시 종료. 태블릿에서 먼저 보고됐다. 폰이 정상이었다면 폰은 아직 v0.1.6 이하였다는 뜻이다(이 크래시는 화면 크기와 무관하게 결정적이라 v0.1.7 폰에서도 난다. 폰 크기 에뮬레이터에서 확인).
- 스택(릴리스 APK, `mapping-v0.1.7.txt`로 복원): `NullPointerException` at `ReaderViewModel$1.invokeSuspend(ReaderViewModel.kt:89)` ← `ReaderViewModel.<init>` ← `ReaderScreen.kt:82`.
- 원인: Kotlin은 속성 초기화와 `init`을 **소스 순서대로** 실행한다. `init`의 `viewModelScope.launch { thumbnails.state.collect … }`는 `Dispatchers.Main.immediate`라 그 자리에서 바로 실행되는데,
  `thumbnails`는 클래스 아래쪽에 선언되어 아직 null이었다. v0.1.7 리팩터링(1f9a66c)이 만든 결함이다.
- 왜 CI가 못 잡았나: CI는 컴파일·단위 테스트·린트만 본다. `ReaderViewModel`을 실제로 생성하는 테스트가 없었고 리더를 실행해 본 적도 없었다.
  결과적으로 **v0.1.7의 리더 변경분 전체가 한 번도 실행되지 않은 채 배포됐다.**
- 해결: 속성을 모두 `init` 위로 옮기고, 그 규칙을 주석과 `CLAUDE.md`에 남겼다. 생성자를 실제로 돌리는 회귀 테스트 `ReaderViewModelInitTest`를 추가했다(수정 전 코드에서 같은 NPE로 실패 → 수정 후 통과 확인).
  저장소 전체에서 `init` 뒤에 선언된 속성은 이제 없다.
- 재발 방지: 릴리스 전에 R8이 적용된 APK를 에뮬레이터에 설치해 리더를 실제로 열어 본다(§F-7, `scripts/smoke`).

### I-2. 읽다가 앱이 종료됨: `Coil returned an image that is missing from its disk cache` (CRITICAL, v0.1.3부터, v0.1.9에서 수정)
- 증상: 처음 여는 책을 읽을 때 간헐적으로 종료. 양면 보기(태블릿 가로의 기본값)에서 훨씬 잦고, 폰 세로에서는 드물다.
- 원인: 표시·프리페치·치수 요청이 같은 URL을 동시에 받는데 Coil은 합치지 않는다. 늦게 도착한 응답이 끝난 디스크 캐시 항목을 쓰기로 다시 여는 동안
  `openSnapshot()`이 null을 돌려주고, telephoto 0.16.0은 이때 `error()`를 던진다. telephoto 내부 코루틴이라 앱에서 잡을 수 없다.
  양면에서 잦은 이유: 넘길 때마다 `first-2..last+4` 치수 요청이 나가고, 슬롯 3개 × 2장이 동시에 구성된다.
- 측정(모의 서버가 같은 URL의 두 번째 응답을 늦추는 조건, 실기기 아님): 고치기 전 크래시 난 라운드 태블릿 가로 4/11, 폰 세로 1/8. 지연 없는 평상시 모드에서도 한 번 났다.
- 해결: `SingleFlightInterceptor`로 같은 URL은 한 번에 하나만 처리(뒤 요청은 디스크 캐시 적중) + telephoto 0.19.0(스냅샷이 없으면 서브샘플링 없는 이미지로 대체, 업스트림 #106).
  고친 뒤 0/12 라운드, 중복 다운로드도 요청 394건 중 229건 → 487건 중 0건.

### I-3. Rii 오른쪽 클릭(두 손가락 클릭)으로 리더가 닫힐 수 있음 (v0.1.9에서 대응, 삼성 실기기 미확인)
- 원인: One UI는 설정에 따라 마우스 보조 버튼을 `KEYCODE_BACK`(source = mouse)으로 보낸다는 보고가 있다. API 33+에서 `enableOnBackInvokedCallback=true`면 BACK이 `dispatchKeyEvent` 전에 처리되어 입력원을 알 수 없다.
- 해결: 매니페스트에서 `false`로 명시(예측형 뒤로 가기 애니메이션은 포기)하고, `ReaderKeyEvents.map`에서 마우스발 BACK = 메뉴 토글. 다른 BACK은 그대로 뒤로 가기.
- 확인: `adb shell input mouse keyevent KEYCODE_BACK`으로 메뉴 토글, 일반 BACK으로 나가기를 에뮬레이터에서 확인. 삼성의 실제 매핑은 실기기에서만 확인 가능(TEST_CHECKLIST §9i).

### I-4. 가로 양면에서 읽기 방향을 "세로 넘김"으로 바꾸면 앱이 종료됨 (CRITICAL, v0.1.3부터, v0.1.9에서 수정)
- 증상: `IndexOutOfBoundsException: Index 21 out of bounds for length 21` at `PagedReader`(key 람다). 40쪽 책, 양면 21칸 → 세로 40칸.
- 원인: 가로·세로 페이저가 `pagerState`를 공유한다. 전환하는 컴포지션이 적용될 때, 떠나는 가로 페이저의 derived state가 **새 페이지 수와 옛 key 람다**로 한 번 다시 계산된다. 폰 세로는 두 모드의 칸 수가 같아 나지 않는 태블릿 쪽 크래시.
- 해결: `slotKey`가 `spreads.getOrNull(it)?.key ?: it`로 범위 밖을 허용. 6개 모드 순환을 에뮬레이터에서 확인.

### I-5. 큰 프로그레시브 JPEG를 양면으로 읽으면 시스템이 앱을 종료함 (v0.1.9에서 완화)
- 증상: 크래시 로그 없이 종료, `exit-info`에 `LOW_MEMORY`(importance=100, pss=1.4GB, RAM 2GB 에뮬레이터, 6000×8500 프로그레시브 10쪽). 같은 크기의 일반 JPEG는 네이티브 힙 75MB.
- 원인: 프로그레시브는 `BitmapRegionDecoder` 하나가 약 150MB를 네이티브로 잡고, 양면은 슬롯 3개 × 2장 = 6개가 살아 있다. telephoto는 디코더를 GC 때 해제한다.
- 해결: 아는 페이지 중 2000만 화소 이상이 있으면 양옆 슬롯을 미리 구성하지 않는다(`neighbourSlots`). 정착 시 PSS 약 400MB, 넘기는 순간 최고 약 1GB, 같은 조건에서 종료 안 됨. 그런 책은 넘길 때 잠깐 빈 화면이 보일 수 있다.

### I-6. 리더에서 휠·두 손가락 스크롤이 전혀 동작하지 않음 (v0.1.7 기능, v0.1.9에서 수정)
- 증상: `ACTION_SCROLL`이 Activity까지 오지만(`source=MOUSE`) 리더의 Compose 포인터 입력에는 전달되지 않는다. 넘김·웹툰 모두 무반응. 서재·상세에서는 정상 처리된다(`handled=true`).
- 원인: 리더에서만 전달되지 않는 이유는 확정하지 못했다.
- 해결: 키와 같은 경로로 처리. `MainActivity.dispatchGenericMotionEvent` → `ReaderKeyEvents.onWheel` → 넘김은 280ms에 1장, 웹툰·가로 연속은 플랫폼 스크롤 배율로 애니메이션 없이 이동. 시트·다이얼로그는 자기 창이라 영향 없음.
- 주의: 연속 모드를 애니메이션으로 처리하면 터치패드의 작은 값들이 줄을 서서 손을 뗀 뒤에도 수 초간 움직인다. 가로 스크롤은 우→좌 모드에서 부호를 뒤집어 손 방향을 따른다.

### I-7. 리더를 연 직후·터치 직후 첫 방향키가 사라짐 (v0.1.7 기능, v0.1.9에서 수정)
- 원인: `ViewRootImpl.checkForLeavingTouchModeAndConsume`. 터치 모드에서 탐색 키(방향키·Space·Enter·PgUp/Dn·Home/End)는 포커스를 줄 뷰가 있으면 "터치 모드 벗어나기"로 소비되고 `dispatchKeyEvent`까지 오지 않는다. 마우스 클릭·휠도 터치 모드로 들어간다. `M` 같은 입력 키는 소비되지 않는다.
- 해결: 리더가 열려 있는 동안 `decorView.descendantFocusability = FOCUS_BLOCK_DESCENDANTS`(창에 포커스 받을 뷰가 없으면 소비되지 않음), 마지막 리더가 나갈 때 `FOCUS_AFTER_DESCENDANTS`로 복구. 키는 Activity에서 처리하므로 뷰 포커스가 필요 없다.
- 거쳐 간 방법: `requestFocus()`는 소용없다(`AndroidComposeView`가 포커스를 가져도 소비됨). `view.isFocusable = false`는 동작하지만, `isFocusableInTouchMode`까지 지워 "다음 작품" 뒤 서재 검색창에 입력이 안 되었고(실제로 겪음), 복구 순간 시스템이 포커스를 다시 배정해 키보드로 읽다 나오면 검색창에 포커스가 갔다.

### I-8. 양면에서 화면 가운데를 탭해도 메뉴가 안 나오고 페이지가 넘어감 (v0.1.9에서 수정)
- 원인: 탭 존을 탭한 페이지 한 장의 범위로 계산해, 가운데(제본선)가 각 페이지의 가장자리 존이 됐다. 메뉴는 화면 1/4·3/4 지점에서만 나왔다. 터치패드 클릭도 같다.
- 해결: `spreadBounds`로 펼침 전체를 범위로 계산.

### I-9. 터치 드래그가 키 넘김을 끊으면 탭·키 넘김이 멈출 수 있음 (v0.1.9에서 수정)
- 원인: `MutatorMutex`는 우선순위가 밀린 스크롤에 `CancellationException`을 던진다. `collect` 안의 `animateScrollToPage`에서 나면 수집 코루틴 자체가 조용히 끝난다. 웹툰의 `scrollEvents`는 다시 시작되지 않아 세션 내내 멈춘다.
- 해결: `scrollIgnoringInterruption`: 그 스크롤만 끝내고, 효과 자체가 취소된 경우만 전파. 단위 테스트는 실제 `MutatorMutex`로 확인.
- 드래그에 거부된 점프는 `currentPage`를 화면의 페이지로 되돌린다(안 그러면 다음 양면 재구성 때 뒤늦게 그 페이지로 이동). 넘김·점프 수집기는 양면이 재구성돼도 다시 시작하지 않는다(재시작하면 진행 중인 넘김이 취소되어 페이저가 두 슬롯 사이에 멈추고, 그 사이의 키가 사라진다).

### I-10. Esc 두 번·뒤로 화살표 두 번 탭으로 화면이 하나 더 닫히거나 빈 화면이 됨 (v0.1.9에서 수정)
- 원인: 전환(0.7초) 중에도 옛 화면이 살아 있어 `popBackStack()`이 두 번 실행된다. 스택이 [홈, 리더]면 홈까지 지워져 빈 NavHost가 된다.
- 해결: 화면의 뒤로 가기를 `dropUnlessResumed`로 감쌈. 전환 중의 두 번째 입력은 무시.
- 같은 창의 다른 문제: 닫히는 리더가 0.7초 동안 키·휠을 계속 받아 페이지가 밀리거나, 마지막 쪽이면 다음 작품이 저절로 열렸다(`popUpTo`가 찾을 리더가 없어 그냥 쌓임). 리더의 lifecycle이 STARTED 아래면 입력과 `onOpenNext`를 버린다.
- 반대 방향: 리더를 여는 버튼을 빠르게 두 번 누르면 리더가 둘 쌓일 수 있고, 아래 리더를 닫을 때 옛 페이지로 진행률이 되감긴다(코드 근거, 낮은 확률). 리더 열기에 `launchSingleTop`.

### I-11. 깨진 페이지의 "다시 시도"가 복구되지 않음 (v0.1.9에서 수정)
- 원인: 재시도가 디스크 캐시의 같은 파일을 다시 읽었다. 프록시 오류 페이지처럼 200으로 받은 내용이 캐시되면 캐시를 비우기 전까지 영구히 실패했다.
- 해결: 재시도는 `CachePolicy.WRITE_ONLY`로 다시 받고, 웹툰 타일은 `store.evict` 후 다시 받는다.
- 같은 원인: 웹툰은 페이지 치수를 알아야 행을 그리는데, 깨진 파일은 치수를 못 읽어 버튼 없는 스피너로 영구히 남았다. `sizeFailures`로 실패를 표시해 "다시 시도"를 보여 주고, 누르면 캐시를 지우고 다시 받는다.

### I-12. 기기 저장 공간이 꽉 차면 넘길 때 앱이 종료될 수 있음 (v0.1.9에서 수정, 코드 근거)
- 원인: 진행률 저장의 `SQLiteException`이 `viewModelScope`에서 잡히지 않았다. 설정 쓰기(DataStore)의 `IOException`도 호출하는 곳 대부분에서 잡히지 않았다. 디스크가 꽉 찬 상황을 실제로 재현하지는 않았고, 쓰기가 실패하는 가짜 DAO로 단위 테스트했다.
- 해결: `writeLocally`가 진행률 쓰기 실패를 잡아 메시지를 한 번만 띄우고, `SettingsRepository.edit`이 `IOException`을 잡는다(변경은 사라지고 화면은 이전 값을 보여 줌). 읽기는 계속된다.
- 남은 것: 꽉 찬 디스크에서 앱을 새로 시작할 때 Room이 첫 쿼리에서 실패할 가능성(BACKLOG).

### I-14. 리더에서 돌아온 상세 화면의 진행률·"이어 읽기 (Np)"가 갱신되지 않음 (v0.1.7 기능, v0.1.9에서 수정)
- 원인: 리더가 위에 있는 동안 상세 화면은 구성에서 빠지고, 돌아오면 새로 구성된다. `remember`로 세던 재개 횟수가 0부터 다시 시작해 "두 번째 재개부터 다시 읽기" 조건이 참이 되지 않았다.
  v0.1.7에서 넣었지만 리더가 열리자마자 죽어(§I-1) 실행된 적이 없었다.
- 영향: 표시만 낡는다. "이어 읽기"는 -1로 열려 리더가 기기·서버 중 최신 위치를 고르므로 위치는 맞다.
- 해결: 재개 횟수를 ViewModel이 센다(`onResumed`, `LifecycleResumeEffect`). 앱이 백그라운드에서 돌아올 때도 같은 경로로 다시 읽는다.
- 발견: `scripts/smoke`의 `closing_wheel`(책을 닫고 3초 뒤 상세 화면 진행률 확인). 모의 서버 로그에 상세 화면의 메타데이터 재요청이 아예 없었다.

### I-15. 웹툰에서 End로 마지막 쪽에 못 닿음 (v0.1.2부터 추정, v0.1.10에서 수정)
- 증상: 처음 여는 웹툰 책에서 End(또는 마지막 쪽 점프)를 누르면 마지막 쪽 시작 부분에 멈추고 표시가 "5 / 6"이다. 조금 더 내리면 끝까지 간다. 크래시는 없다.
- 원인(모의 서버 로그로 확인): 마지막 쪽 파일은 점프 뒤에야 처음 요청된다. 그때까지 그 쪽은 0.7 비율 임시 줄이라 목록이 짧게 끝나 `scrollToItem`이 끝에 걸려 멈추고, 실제 크기(800×20000)가 오면 줄이 길어지지만 화면은 그 자리를 지킨다.
- 발견: v0.1.9 재실행의 `phone`(앱 데이터를 지운 직후라 크기 캐시가 비어 있었다). 같은 시험이 앞선 전체 실행에서는 크기가 이미 캐시돼 통과했다.
- 해결(v0.1.10): 점프할 때 대상 쪽과 다음 두 쪽의 크기를 먼저 요청하고, 그 줄들이 임시 줄에서 벗어날 때까지 최대 3초 기다린 뒤 스크롤한다. 크기 읽기에 실패한 쪽("다시 시도" 줄)은 기다리지 않는다.
  점프 효과는 `items`가 바뀔 때마다 다시 시작되면 기다림이 끊기므로 `jumpEvents`만 키로 두고 최신 줄 목록은 `rememberUpdatedState`로 읽는다.
- 시험: `webtoon` 시나리오가 시작할 때 `page_info`를 지워 매번 크기를 모르는 마지막 쪽에서 End를 누른다(폰 크기에서만 임시 줄이 화면보다 짧아 드러난다).

### I-13. 네이티브 크래시·메모리 종료는 크래시 로그에 남지 않음 (v0.1.9에서 보강)
- 해결: API 30+에서 다음 실행 때 `getHistoricalProcessExitReasons`로 네이티브 크래시·ANR·화면에 떠 있을 때의 강제 종료를 찾아 설정 → 정보 → 최근 크래시 로그에 남긴다. 사용자가 adb 없이 원인을 알려 줄 수 있다.
  `adb shell kill -11 <pid>`로 "네이티브 크래시" 기록을 확인.

## J. 서버 스캔 API 실측 (2026-12-16, LANraragi `dev` 소스로 확인 — 실서버 확인은 TEST_CHECKLIST §9k)
클라우드 세션에서는 `raw.githubusercontent.com`으로 LANraragi 소스 파일을 받을 수 있었다(GitHub API로 다른 저장소 조회는 §B-2대로 막힘).

### J-1. `/api/plugins/queue`는 태그를 저장하지 않는다 (설계 가정 오류)
- 사실: `run_plugin` Minion 작업은 `use_plugin`만 호출해 `{type, success, error, data:{new_tags, title?, summary?}}`로 `finish`한다. DB 쓰기는 없다.
  웹 UI의 일괄 태깅은 웹소켓(`Batch.pm`)에서 `set_tags($id, new_tags, 1)`(덧붙이기)·`set_title`·`set_summary`를 따로 한다.
- 작업은 플러그인이 실패해도 `state: finished`다. 성패는 `GET /api/minion/{job}/detail` 🔑의 `result.success`(0/1). 기본 `GET /api/minion/{job}`에는 `result`가 없다.
- `new_tags`는 기존 태그에 없는 것만, 앞에 공백이 붙은 `" a:b, c:d"` 형태. 제목은 서버 설정 `can_replacetitles`일 때만 온다.
- 대응: 앱이 결과를 읽어 새로 받은 메타데이터에 덧붙이고 `PUT metadata`(덮어쓰기, 세 값 함께)로 저장(`ServerScanController.applyPluginResult`).

### J-2. 그 밖의 응답 형태
- `GET /api/shinobu` → `{operation, success, is_alive: 0/1, pid}`. `POST /api/shinobu/rescan|restart` → `{success, new_pid}` (작업 ID 없음 → 작품 수로 진행 판단).
- `POST /api/regen_thumbs?force=` → `{job}` 🔑. `force`는 `"false"`가 아니면 참으로 본다(문자열 비교).
- `GET /api/plugins/metadata` 🔑 → `PluginInfo` 배열. `icon`(base64), `parameters`, `registry`, `sha256`, `origin` 등 앱이 안 쓰는 키가 있다 → `ignoreUnknownKeys` + Lenient.
  `oneshot_arg`는 문자열 또는 null(선택 인자 설명).
- `DELETE /api/search/cache` 🔑 → `OperationResponse`.

### J-3. `queuePlugin`이 모든 오류를 `HTTP 200`으로 바꿔 구서버·잘못된 키 처리가 죽어 있었음 (코드 검토, 배포 전)
- 원인: `runCatching { decode(send(...)) }`가 `send()`의 401/404/405 예외와 취소까지 삼키고 "작업을 만들지 못함"(HttpError 200)으로 바꿨다.
  그래서 `isMissingEndpoint()`가 한 번도 참이 될 수 없었고, 구서버·틀린 키·네트워크 끊김에서 작품마다 하나씩 실패하며 NAS에 요청을 계속 보냈다.
- 해결: `send()`는 밖에서 호출하고 본문 해석만 `runCatching`. 401·404/405는 즉시, 그 밖의 실패는 연속 3번이면 실행 종료. 테스트로 고정.
- 재발 방지: `runCatching`으로 네트워크 호출을 감쌀 때는 오류 종류가 필요한 호출자가 있는지 먼저 본다(`regenThumbnails`가 올바른 예).

### J-4. "재시작"이 곧 새 파일 찾기다 — 기본 동작·완료 판정을 틀리게 만들었던 것 (묶음 A, 배포 전)
- 사실(서버 소스 `lib/Shinobu.pm`): 감시자는 시작할 때마다 `update_filemap()`으로 filemap에 없는 파일만 처리한다. `rescan`은 그 filemap을 지우고 시작하는 것이라 전부 다시 확인한다.
  앱의 옛 문구 "재스캔은 하지 않습니다"·"디스크를 한 번 모두 읽음"(실제는 파일당 앞 512KB)은 틀렸다. NAS에서 지운 파일은 어느 쪽으로도 목록에서 사라지지 않는다.
- 거짓 "완료 (+0)": 30초 무변화를 완료로 봤지만 큰 서재의 전체 재스캔은 첫 작품까지 더 걸린다. 그 뒤 다시 누르면 돌고 있던 스캔이 죽는다 → 무변화 한도를 늘리고 "아직"이라고 말한다.
- `success: 0`이 HTTP 200으로 올 수 있다 → 본문을 읽어 실패 처리(`ShinobuAction`). `success`가 없는 본문은 성공으로 본다.
- 비밀번호 없는 서버는 키 없이도 🔑 API가 된다 → `has_password`까지 보고 막는다. info를 못 읽었으면 보호된 서버로 간주.
- 실서버에서 아직 확인하지 못한 것: 실제 스캔 시간과 한도(60초/3분/30초)가 맞는지, 423이 실제로 나오는지(TEST_CHECKLIST §9k).

## K. v0.1.11 구현 메모 (2026-12-16, 클라우드 세션 — 빌드는 CI로만 확인)

### K-1. `ArrayDeque.removeFirst()`/`removeLast()`는 compileSdk 35에서 NewApi 위험
- 원인: Android 15(API 35)의 `java.util.List`에 `removeFirst/removeLast`가 생겼다. Kotlin 컬렉션에서 이 이름을 부르면 상황에 따라 JDK 메서드로
  해석되어 API 28~34 기기에서 `NoSuchMethodError`가 날 수 있고 린트가 NewApi로 잡는다.
- 대응: 서재 보기 스택은 `removeAt(0)`과 `removeLastOrNull()`(Kotlin 전용)만 쓴다. 새 코드도 같은 규칙.

### K-2. 서재: 새 검색 결과가 옛 스크롤 위치(중간)에서 보임
- 증상(코드 확인): 키가 `arcid`인 격자에서 항목 목록이 통째로 바뀌면 `LazyGridState`가 옛 인덱스를 그대로 써서 새 결과의 중간을 보여 준다.
- 해결: 보기 스택에 push할 때 `pendingScroll = -1 to 0`(헤더 위, 맨 위)으로 한 번 스크롤. 복원 때는 저장한 (index, offset)으로.

### K-3. 스낵바 "실행 취소"가 바로 사라짐 (구현 중 코드 검토로 발견, 배포 전)
- 원인: 알림 `StateFlow`를 `LaunchedEffect(notice)` 안에서 **먼저** null로 비우면 키가 바뀌어 그 효과(=표시 중인 `showSnackbar`)가 즉시 취소된다.
- 해결: `showSnackbar`가 끝난 뒤(결과 처리 후)에 `consumeNotice()`. 새 알림이 오면 이전 효과는 취소되고 새 것이 표시된다(`ArchiveQuickSheetHost`).

### K-4. CI에서 `ArchiveQuickControllerTest`가 `ConcurrentModificationException` (커밋 2b105ab)
- 원인: 요청 기록용 `Collections.synchronizedList`를 `count {}`/`none {}`로 **잠금 없이 순회**하는 동안 MockWebServer 스레드가 즐겨찾기 새로고침 요청을 추가했다.
  `synchronizedList`는 개별 메서드만 동기화하고 반복(iterator)은 호출자가 잠가야 한다.
- 해결: 테스트에서 `synchronized(requests) { requests.toList() }` 스냅샷으로만 순회. 새 MockWebServer 테스트도 같은 방식.

### K-5. CI에서 `ServerScanControllerTest > initializationError` (`InvalidTestClassError`, 커밋 9e2fbd7)
- 원인: `fun test() = runBlocking { … withTimeout { state.first { … } } }`처럼 블록의 마지막 식이 값을 돌려주면 테스트 메서드의 반환형이 `void`가 아니게 되어
  JUnit 4가 클래스 전체를 거부한다(그 클래스의 테스트가 하나도 안 돈다).
- 해결: 그런 테스트는 `runBlocking<Unit> { … }`. 새 테스트는 마지막 줄이 단언(assert)인지, 아니면 `<Unit>`을 붙였는지 확인.

### K-6. 코드 검토(2026-12-16)로 고친 것 — 배포 전
- 스낵바 "실행 취소"를 보여 주는 `LaunchedEffect`가 화면 이동으로 취소되면 알림이 남아 돌아올 때 다시 뜨고, 그때의 실행 취소가 리더에서 그사이 읽은
  진행률을 덮어쓸 수 있었다 → `finally`에서 id가 같을 때만 소비, 소비 뒤 `undo`는 무시. 서버 스캔 화면의 스낵바 문구도 같은 방식.
- 완독 표시가 서버 진행률을 먼저 올려, 실행 취소 뒤 리더가 마지막 쪽에서 열렸다 → 서버 전송은 스낵바가 실행 취소 없이 끝난 뒤.
- 태깅 중 서버 주소/키를 바꾸면 새 서버로 큐·폴링·`PUT`이 계속돼 남의 작품에 태그를 덧붙일 수 있었다 → 설정 변경 시 취소·초기화, 작업의 `task`·`args[1]` 확인.
- 재스캔 10분 상한이 실제 경과 시간이라, 화면을 떠났다 늦게 돌아오면 바로 "시간 초과" → 폴링한 시간만 센다.
- 서재: 기록 Flow가 처음엔 빈 목록이라 탭 복귀 첫 프레임에 이어 읽기 줄이 없어 저장·복원 인덱스가 1칸 어긋남 → 앱 수명 `stateIn`(null=미로딩) + 미로딩 중에는 저장·복원 안 함.
- `ArchiveQuickController`의 `runCatching`이 `CancellationException`을 삼킴 → `attempt`(취소 재던짐).
- 컴파일 오류 `Name contains illegal characters: :` (커밋 514d8e9): 백틱 테스트 이름에 `:`를 넣음. JVM/DEX 이름 규칙상 백틱 이름에 `: . ; / [ ] < >`는 못 쓴다.
- `smoke_scan.py`의 `scroll_to("실행")`이 "실행 중 (PID …)"에 먼저 걸려 태깅이 시작되지 않음 → `exact` 인자.

### K-7. `LibraryViewModelTest`가 가끔 `IllegalStateException at TestMainDispatcher.kt:72`로 실패 (릴리스 모의 실행 51456611380, 1차)
- 증상: 서로 이웃한 테스트 2개가 함께 실패. 앞의 것은 `@After`의 `resetMain()`에서 `IllegalStateException`(원인: `TestMainDispatcher.kt:76`),
  뒤의 것은 `setMain()`에서 `IllegalStateException`(원인: 앞 테스트의 `resetMain()` 줄)과 `UninitializedPropertyAccessException`(`server`). 재실행하면 통과.
- 원인: 테스트가 끝나도 ViewModel의 `init` 요청(카테고리·북마크·info)이 아직 돌고 있었다. OkHttp 응답이 IO 스레드에서 `Main`으로 돌아오며 `Dispatchers.Main`을 읽는 순간
  `resetMain()`이 바꾸면 coroutines-test가 "used concurrently with setting it"을 던진다. 읽는 쪽에서 감지한 오류는 **기억했다가 다음 `setMain()`에서** 던지므로 죄 없는
  다음 테스트까지 실패한다(그 테스트는 `setUp` 첫 줄에서 죽어 `server`가 초기화되지 않음). `server.shutdown()`은 진행 중인 코루틴을 기다리지 않는다.
- 같이 있던 문제: `UnconfinedTestDispatcher`는 응답을 받은 IO 스레드에서 ViewModel 코드를 그대로 이어 실행해, 앱과 달리 여러 스레드가 ViewModel 상태를 동시에 만졌다.
- 해결: 공용 규칙 `MainDispatcherRule`. ① ViewModel은 `main.track(...)`으로 만들고, 끝나면 스코프를 취소하고 **join한 뒤** `resetMain()`. ② 실제 스레드 하나가 메인 스레드 역할을 하고
  (`Main.immediate`도 앱과 같게) 테스트 본문도 `main.runTest { }`로 거기서 돈다. ③ 메인 스레드의 미처리 예외가 있으면 테스트 실패(§I-1 같은 결함).
- 재발 방지: 새 ViewModel 테스트는 `setMain`/`resetMain`을 직접 부르지 말고 이 규칙을 쓴다. 가상 시간이 아니므로 ViewModel의 `delay`는 실제로 흐른다.

### K-8. 빠른 메뉴의 "상세 보기"가 가려지거나 누르려는 순간 밀림 (코드 검토, 배포 전)
- 증상(추정 포함): 이어 읽기를 길게 눌러도 상세로 가는 행이 안 보임. 시트가 열린 뒤 다른 행이 눌림.
- 원인: `ModalBottomSheet` 기본값은 내용이 길면 **반만** 연다. "상세"가 맨 아래 행이라 가려졌고, 메타데이터가 도착하면 위쪽에 별점·즐겨찾기 행이 끼어들어 아래 행이 밀렸다.
- 해결: `rememberModalBottomSheetState(skipPartiallyExpanded = true)`, "상세"를 헤더 바로 아래로, 제목은 `minLines = 2`로 헤더 높이 고정. 늦게 나타나는 내용은 모두 그 아래에 둔다.

### K-9. 서재: 칩·정렬을 바꾸거나 ✕를 누르면 보던 자리를 잃음 (사용자 보고, v0.1.11 묶음 A)
- 원인: 보기 스택에 검색·카테고리만 넣었다. 칩·평점·정렬은 그대로 재조회했고, ✕와 치다 만 글자도 재조회를 일으켰다. 정렬은 메모리에만 있어 재시작마다 초기화됐다.
- 해결: 모든 조건 변경을 push하고, 새 조건이 스택 맨 위와 같으면 복원한다. 치다 만 글자(`hasDraftText`)와 제출된 조건(`hasActiveFilters`)을 나눠, 재조회 판단에는 뒤의 것만 쓴다.
- 주의: "맨 위로" 같은 일회성 화면 명령은 화면이 소비해야 한다(`pendingScroll` + `scrollRestored`). 소비 없이 토큰만 올리면 `LaunchedEffect(token)`이 화면에 돌아올 때마다 다시 실행된다.

### K-10. 진행률이 옛 쪽으로 되감김 (코드 검토 F1·F2, v0.1.11 묶음 A)
- F1 증상: 40쪽까지 읽고 리더의 "새로고침"을 누르거나 시스템이 앱을 종료했다 복원하면, 리더를 **열 때 요청한 쪽**으로 돌아가고 0.7초 뒤 그 쪽이 기기·서버에 저장된다.
  원인: `load()`가 매번 `requestedPage`를 썼다. 해결: 한 번 로드된 뒤에는 현재 쪽, 복원된 ViewModel은 `SavedStateHandle`에 저장한 쪽(`reader_current_page`, 키 이름은 §K-12)이 `requestedPage`보다 우선.
- F2 증상: 다른 기기에서 더 읽은 책을 이어 읽기 줄·기록 탭으로 열면 이 기기의 옛 쪽이 열리고 서버 진행률도 내려간다.
  원인: 로컬 기록의 쪽 번호를 그대로 넘겼다. 해결: 미완독이면 `-1`(리더가 로컬·서버 중 큰 값). 완독이면 0, "처음부터 읽기"도 0(의도한 되감기).
- 규칙: 특정 쪽을 **지정해 여는** 곳(목차·전체 페이지·처음부터)만 쪽 번호를 넘기고, "이어서"는 항상 `-1`.

### K-11. 동기화 파일에 서버 주소의 `user:pass@`가 그대로 들어감 / 이상한 목차 하나로 화면이 죽음 (묶음 A)
- 동기화: `SyncMerge.serverId`가 스킴만 떼고 userinfo를 남겼다. 화면과 SECURITY.md는 "서버 주소를 넣지 않는다"고 적혀 있어 사실과도 달랐다.
  해결: userinfo 제거 + 문구 정정. 합칠 때 파일 쪽 값도 같은 함수로 정리해야 한다 — 안 그러면 옛 파일이 "다른 서버"로 보여 기록을 건너뛴 채 덮어쓴다.
  userinfo를 쓰는 주소라면 두 기기의 앱을 모두 갱신해야 한다(옛 앱은 정리된 파일을 다른 서버로 본다).
- 목차: `JsonElement.jsonPrimitive`는 값이 객체·배열이면 **예외를 던진다**. 관대한 파싱에는 `as? JsonPrimitive`를 쓴다.

### K-12. "이어 읽기"가 항상 1쪽에서 열리고 서버 진행률까지 1로 내려감 (BLOCKER, §K-10의 수정이 만든 결함, 배포 전)
- 증상(코드 검토로 발견): `-1`로 여는 모든 경로(이어 읽기 줄·기록·상세 "이어 읽기"·다음 작품)가 0쪽에서 시작하고, 0.7초 뒤 기기 기록과 서버 `PUT progress/1`로 저장된다. 동기화가 다른 기기로 퍼뜨린다.
- 원인: 현재 쪽을 `SavedStateHandle`의 `"page"`에 저장했다. `createSavedStateHandle()`은 화면의 **라우트 인자로 채워진** 핸들을 준다. `ReaderRoute(id, page)`의 인자 이름도 `page`라,
  새로 연 리더가 자기 인자 `-1`을 "복원된 쪽"으로 읽고 0으로 잘라 썼다. 로컬·서버 비교에는 도달하지 못했다.
- 왜 테스트가 못 잡았나: 테스트가 빈 `SavedStateHandle()`로 ViewModel을 만들었다. 실제 내비게이션은 빈 핸들을 주지 않는다.
- 해결: 키를 `reader_current_page`로 바꿨다. 다른 저장 키(`library_*`)는 겹치지 않음을 확인했고, 두 ViewModel의 키가 라우트 인자 이름과 겹치면 실패하는 테스트를 넣었다(`RouteArguments.kt`).
- 규칙: **`SavedStateHandle` 키는 라우트 인자 이름과 같으면 안 된다. ViewModel 생성 테스트의 핸들에는 라우트 인자를 미리 넣는다.** 인자가 있는 라우트를 추가하면 `RouteArguments.kt`에도 추가한다.
- 함께 고침: 로컬은 읽는 중인데 서버만 완독이면 0쪽에서 다시 시작해 서버를 1로 내렸다 → 마지막 쪽에서 연다. 처음부터 다시 읽는 것은 로컬이 완독이거나, 로컬 기록 없이 서버가 완독일 때만.

## L. 릴리스 CI 강화 (묶음 R, 2026-12-23)

### L-1. 무엇이 문제였고 어떻게 바꿨나
- 문제: 서명 키스토어·비밀번호가 태그로만 고정된 서드파티 액션과 **같은 잡**에 있었고 그 잡이 `contents: write`였다. 액션 태그가 바꿔치기되면
  키가 새고, 새어 나간 키로 서명한 APK는 앱의 서명 검사를 통과한다.
- `release.yml`을 셋으로 나눴다. 서명 키와 게시 권한을 함께 가진 잡이 없다.
  | 잡 | 권한 | 비밀 | 하는 일 |
  |---|---|---|---|
  | `checks` | `contents: read` | 없음 | 버전 확인, 단위 테스트, 의존성 잠금, Trivy |
  | `build` | `contents: read`, Environment `release` | 서명 4개 | 서명 빌드·검증, `release-dist` 아티팩트. Gradle 캐시 끔 |
  | `publish` | `contents: write` | 없음 | 체크섬 재확인 후 GitHub Release 게시 |
- `build`는 `checks`가 검사한 **커밋 SHA**를 받는다(그 사이 태그가 옮겨져도 같은 코드). 모든 checkout은 `persist-credentials: false`.
- 서명 검증에 "키스토어의 인증서 지문 = APK의 인증서 지문"을 추가했다. `app/build.gradle.kts`는 키스토어가 없으면 **디버그 키로 조용히 대체**하므로
  v3 `true`(§C-10)만으로는 엉뚱한 키로 서명된 APK를 못 거른다.
- 태그는 `vX.Y.Z`만. `-beta.1` 같은 접미사는 정식판과 versionCode가 같아 정식판 갱신을 막는다(M2). 접미사 태그를 push하면 워크플로가 **아예 시작되지
  않고**(필터), 수동 실행에 넣으면 오류로 끝난다. 숫자는 `10#`으로 읽는다(`v0.1.08`이 bash에서 8진수 오류가 되는 것 방지).

### L-2. 액션 SHA 고정
- 모든 `uses:`는 `@<40자 SHA> # vX.Y.Z`. SHA는 `git ls-remote https://github.com/<o>/<r> 'refs/tags/*'`로 얻고, 주석 있는 태그는 `^{}` 줄의 값(커밋)을 쓴다.
  Dependabot(github-actions, 7일 대기)이 SHA와 주석을 함께 올린다. 점검: `grep -rn 'uses:' .github/workflows | grep -vE '@[0-9a-f]{40} # v'`가 비어야 한다.
- **Trivy(GHSA-69fq-xp46-6x23, 2026-03-19~20)**: 권고문에 따르면 `trivy-action` 태그 0.0.1~0.34.2와 `setup-trivy`가 악성 커밋으로 바뀌었고 trivy v0.69.4 바이너리도 오염됐다.
  안전하다고 명시된 것은 `trivy-action` 0.35.0, `setup-trivy` v0.2.6, trivy v0.69.2·v0.69.3.
  - 고정한 것: `trivy-action` **v0.36.0 → `ed142fd0673e97e23eac54620cfb913e5ce36c25`**.
  - 고른 근거: 사고 한 달 뒤(커밋·태그 2026-04-22) 나온 버전으로 영향 범위 밖, 커밋이 `master` 이력에 있음(`git merge-base --is-ancestor`), 안에서 부르는 액션도
    전부 SHA 고정(`setup-trivy@3fb12ec1…` = 권고문의 안전판 v0.2.6), 기본 trivy는 v0.70.0. 한계: 저장소 이력과 권고문으로 판단한 것이지 코드 전체를 감사한 것은 아니다.
- `setup-gradle` v6의 기본 캐시(`enhanced`)는 비공개 소스 구성 요소라 MIT인 `cache-provider: basic`을 쓴다.
- `action-gh-release`는 최신 v3.1.0(2026-12-16)이 업로드 동작을 크게 바꾼 직후라 v3.0.6으로 고정했다(이 액션은 모의 실행으로 시험할 수 없다).
- Gradle 배포본도 `distributionSha256Sum`으로 고정했다. `services.gradle.org`의 `.sha256`은 `downloads.gradle.org`로 넘어가 클라우드 세션에서 403 →
  공식 목록 <https://gradle.org/release-checksums/>에서 확인했다. Gradle을 올릴 때는 이 줄도 함께 바꾼다(안 바꾸면 빌드가 바로 실패).

### L-3. 보안 스캔이 조용히 멈추던 것 (L11)
- CodeQL `init`/`analyze`의 `continue-on-error`와 mobsfscan의 `|| true`를 없앴다. 실패를 눈감아 주는 것은 code scanning으로의 SARIF **업로드**뿐이다(CodeQL은 분석과 업로드를 별도 단계로 분리).
- mobsfscan은 1.2.0으로 고정. 발견과 고장 모두 종료 코드 1이라 `--no-fail`로 발견은 통과시키고 고장만 실패시킨다. semgrep이 없거나 실패하면 **종료 코드 0**에
  JSON `errors`에만 남으므로 그 필드도 검사한다(로컬 venv에서 재현: `bin`이 PATH에 없으면 Kotlin 규칙이 통째로 빠진다).
- 이렇게 해서 드러난 것: ERROR `android_kotlin_intent_redirection`(`InstallResultReceiver.kt`)이 이전 실행에서도 나오고 있었지만 아무도 알 수 없었다.
  수신기는 `exported=false`이고 `PackageInstaller`가 준 확인 인텐트를 여는 표준 방식이라 오탐으로 판단. 매니페스트와 `UpdateManager`(명시적 `PendingIntent` 하나)를 다시 확인하고 `.mobsf`에 근거와 함께 등록했다(묶음 A).

### L-4. 모의 실행 (태그·실제 키 없이 파이프라인 전체 시험)
- Actions → Release → Run workflow → 브랜치 선택, `dry_run` 체크. 또는
  `gh api -X POST repos/SUS7898/lanraragi-app/actions/workflows/release.yml/dispatches -f ref=<브랜치> -f 'inputs[dry_run]=true'`.
- 다른 점은 셋뿐: 하루짜리 임시 키로 서명, Environment `release`를 쓰지 않음(승인 대기·비밀 없음), `publish`를 건너뛰고 게시할 파일 목록만 출력.
- 주의: 서명 비밀이 **저장소 수준**에 있는 동안은 모의 실행에서도 GitHub가 그 값을 러너에 넘긴다(어느 단계도 쓰지 않지만, 로그에서 `lrrviewer`가 `***`로
  가려지는 것이 그 증거 — `KEY_ALIAS` 값). §L-5의 2번(Environment로 이동 + 저장소 비밀 삭제)을 해야 모의 실행이 실제 키와 완전히 분리된다.
- `release.yml`이나 액션 핀을 바꾸면 태그 전에 한 번 돌린다. `publish` 잡(다운로드·게시)은 모의 실행으로 확인되지 않는다.

### L-5. 사용자가 GitHub에서 할 일 (코드로 못 하는 것)
1. Settings → Environments → **`release`** 생성, Required reviewers = 본인("Prevent self-review"는 끔). 만들기 전에 태그를 push하면 GitHub가 보호 규칙 없는 `release`를 자동으로 만든다.
2. 서명 비밀 4개를 그 Environment secrets에 등록하고 **저장소 수준의 같은 비밀은 삭제**. 값을 다시 볼 수는 없으므로 보관해 둔 키스토어에서 새로 넣는다. 삭제 전까지는 저장소 비밀로도 동작하지만 다른 워크플로가 읽을 수 있다.
3. Settings → Rules → Rulesets → 태그 ruleset `v*`: 수정·삭제 금지(생성은 본인만).
4. Settings → General → Releases → **immutable releases** 켜기.
5. 계정 2FA/패스키 확인.
6. 키스토어(`.jks`)와 비밀번호의 오프라인 백업 확인. 잃으면 기존 설치본을 갱신할 수 없다.

## M. 끊기는 망과 보안 보강 (v0.1.12 묶음 B)

### M-1. 첫 요청이 실패하면 바로 오류 화면, 자동 재시도의 최대 대기 시간
- 증상: 자다 깨는 NAS, 지하철의 짧은 끊김, 백엔드가 아직 안 뜬 역방향 프록시(502~504)에서 서재·리더가 오류로 끝나 손으로 다시 시도해야 했다.
- 해결: `data/RetryInterceptor.kt`. **설정한 서버로 가는 GET만**, 연결 실패·타임아웃·502/503/504에 1초·3초 뒤 최대 2번. PUT/POST/DELETE는 응답만 잃었을 수 있어 절대 반복하지 않는다.
  인증서 오류, 앱이 스스로 막은 요청(`LrrException`), 취소된 요청도 반복하지 않는다. 진행 중이면 `AppGraph.networkStatus` → 로딩 문구 "서버 응답을 기다리는 중…(다시 시도 n/2)".
- **OkHttp의 `retryOnConnectionFailure`와 겹치지 않는 이유**: 그쪽은 같은 호스트의 **다른 주소**로 옮기거나 끊긴 풀 연결을 새로 여는 것뿐이고, 응답을 기다리다 난 타임아웃은 반복하지 않는다.
- **최대 대기**(첫 시도부터 45초가 지나면 새 시도를 시작하지 않는다):
  | 상황 | 전 | 지금 |
  |---|---|---|
  | 연결이 안 열림(꺼진 NAS, 주소 1개) | 15초 | 15+1+15+3+15 = **49초** |
  | 연결은 되는데 응답이 없음(읽기 60초) | 60초 | 60초(45초가 지나 반복하지 않음) |
  | 이론상 최악: 45초 직전에 실패 → 3초 쉼 → 연결 15초 + 읽기 60초 | 75초 | **약 123초** |

  IPv4·IPv6 주소가 둘 다 응답하지 않으면 연결 한 번이 30초가 된다(30+1+30 = 61초에서 끝).
- 한계: 응답 **헤더를 받은 뒤** 본문이 끊긴 것은 반복하지 않는다(인터셉터는 헤더에서 끝난다). 그림이 중간에 끊기면 지금처럼 쪽의 "다시 시도".
- 함정 1: Coil은 기기가 오프라인이라고 보면 `only-if-cached`로 보내 OkHttp가 만든 가짜 504를 즉시 받는다. 재시도가 끼어들 틈이 없으므로 `ConnectivityChecker.ONLINE`으로 항상 실제로 시도한다.
  `networkResponse == null`인 504는 재시도 대상에서 뺀다.
- 함정 2: `call.execute()`는 코루틴을 취소해도 멈추지 않아, 화면을 떠난 뒤에도 재시도가 돌았을 것이다. `LrrApi.fetchText`가 취소되면 GET을 `call.cancel()`하고 `CancellationException`으로 끝낸다
  (취소로 생긴 `IOException("Canceled")`이 오류로 보이면 안 된다). 시작한 쓰기는 예전처럼 끝까지 간다.
- 함정 3: 재시도 테스트의 서버 주소는 `127.0.0.1`로 쓴다. `localhost`는 `::1`도 뜻해서 OkHttp가 스스로 한 번 더 시도한다.

### M-2. 끊긴 망에서 목록 끝의 "더 받기"가 무한 반복(F14), NAS가 깬 뒤 카테고리가 비어 있음(F7)
- F14 원인: 더 받기가 실패하면 로딩 행이 사라지며 격자의 항목 수가 바뀌고, 그 변화가 다시 `loadMore()`를 불렀다. 해결: 실패하면 `loadMoreError`로 멈추고 목록 끝에 "다시 시도" 행. 그 행·새로고침·다른 보기로 이동해야 재개.
- F7 원인: 카테고리·즐겨찾기·서버 정보는 시작할 때 한 번만 읽었다. 해결: 당겨서 새로고침과 "다시 시도"는 `refreshAll()`로 함께 읽고, 한 번도 못 읽었으면 목록이 성공한 직후 다시 읽는다.
  "비어 있으면"이 아니라 "읽은 적이 없으면"이다. 카테고리가 원래 없는 서버에서 검색할 때마다 요청이 늘지 않게 하려는 것.

### M-3. 미리 받기가 지금 볼 쪽을 늦춤(S-7), 무응답 서버에서 오류가 몇 분 뒤에 나옴
- 원인 1: OkHttp는 호스트당 동시 5개까지만 보낸다. 미리 받기 3~4개가 그 자리와 대역폭을 차지하면 화면의 쪽이 줄을 선다.
- 원인 2: 같은 URL 요청은 하나씩 처리하는데(§I-2), 앞 요청이 타임아웃으로 끝나도 뒤 요청이 각자 처음부터 다시 기다렸다. 재시도(§M-1)까지 겹치면 더 길어진다.
- 해결: `PageRequestQueue`(`data/SingleFlightInterceptor.kt`). 미리 받기는 동시 2개, 앞 요청이 네트워크 오류(`IOException`)로 끝나면 **그때 기다리던** 같은 URL 요청도 같은 오류로 바로 끝난다.
  그 뒤에 온 요청(다시 시도 버튼)은 새로 시작한다. 디코딩 실패는 전파하지 않는다(디코더가 다르면 성공할 수 있다).
- **제한을 OkHttp 인터셉터에 두지 않은 이유**: OkHttp 인터셉터는 이미 호스트당 5개 자리 중 하나를 잡은 뒤에 실행된다. 거기서 순서를 기다리면 미리 받기가 자리를 계속 잡고 있어 오히려 화면의 쪽이 밀린다.
  Coil 인터셉터에서는 자리를 잡기 전에 기다린다. 또 **URL 잠금보다 먼저** 순서를 기다려야 한다. 반대로 하면 아직 줄 서 있는 미리 받기가 그 쪽의 잠금을 쥐고 있어, 그 쪽으로 넘긴 사용자가 함께 기다린다.
- 표식은 Coil 요청의 `Extras`(`markPrefetch()`)라 서버로 나가지 않는다.

### M-4. 서버의 응답을 믿고 아무 주소로나 요청·아무 크기나 읽던 것 (검토 L1·L7·L8)
- **L1**: 연결 테스트가 별도 클라이언트를 써서 "평문 HTTP 허용" 끔을 무시했다. → `LrrApi.probe`도 같은 인터셉터를 쓴다.
- **L7**: 애플리케이션 인터셉터(`LrrAuthInterceptor`)는 **처음 주소만** 본다. 리다이렉트는 `ServerGuardInterceptor`(네트워크 인터셉터)가 홉마다 검사한다.
  - https → http는 누구의 요청이든 거부. 설정한 서버로 간 요청은 다른 **호스트**로 못 넘어간다. 같은 호스트의 다른 포트나 http → https는 허용(HTTPS로 옮겨 주는 서버).
  - 판단 기준은 `chain.call().request()`(처음 요청)다. GitHub에서 시작한 업데이트 다운로드는 다른 호스트로 넘어가는 것이 정상이라 영향받지 않는다. 클라이언트를 둘로 나눌 필요가 없었다.
  - 다음 홉에서 막으면 이미 그 호스트에 연결한 뒤다. 그래서 응답의 `Location`을 먼저 검사한다.
  - 페이지 목록의 절대 URL은 스킴·호스트·포트가 모두 같을 때만 쓴다. 아니면 그 자리에 `LrrUrls.BLOCKED_PAGE`를 넣어 쪽 번호를 지키고, 그 쪽만 오류로 보인다.
- **L8**: API 응답은 64MB, 체크섬 파일은 1MB, 릴리스 정보는 5MB까지만 읽는다(`stringAtMost`: 압축을 푼 뒤의 크기, `Content-Length`가 없어도).
  웹툰 행은 화면 너비 ÷ 종횡비가 높이라, 폭 1px 같은 쪽은 Compose의 크기 한계(약 65,534px)를 넘어 예외로 앱이 종료될 수 있었다(코드 근거, 미재현). 좁은 쪽은 띠를 더 잘게 나누고(`MIN_ROW_ASPECT`), 말이 안 되는 크기만 잘라 보인다.
- 앱이 스스로 거부한 것은 `LrrException.Blocked`/`TooLarge`다. 재시도 대상이 아니다.

### M-5. 동기화 파일의 미래 시각이 영원히 이김, 플러그인이 별점을 바꿀 수 있음 (검토 L3·L9)
- **L3**: 병합은 "최신이 이김"이라 시계가 틀린 기기나 손댄 파일의 미래 시각은 다시는 지지 않는다. → `SyncMerge.plan`이 `now + 1일`보다 늦은 항목(설정·순서·검색 기록·읽기 기록·툼스톤)을 파일에서 무시한다.
  이 기기에 이미 저장된 미래 시각은 설정류는 "지금"으로 고치고 툼스톤은 무시한다. 읽기 기록 행은 그대로 두며, 그 책을 다시 읽으면 바로잡힌다(그전까지 다른 기기의 진행을 받지 못한다).
  이 기기의 시계가 하루 넘게 **느리면** 다른 기기의 정상 기록도 무시된다. 동기화가 안 되면 두 기기의 날짜부터 확인한다.
- `autoCheckUpdates`는 동기화에서 뺐다(파일로 업데이트 확인을 끌 수 없게). 옛 파일의 그 값은 `ignoreUnknownKeys`로 무시된다. 옛 버전 앱이 새 파일을 읽으면 기본값(켬)이 된다.
- 동기화·백업 파일은 5MB까지만 읽는다(기록 약 2만 건). 넘으면 "파일이 너무 큽니다"로 끝난다.
- **L9**: 플러그인 결과의 `rating:`·`date_added:`는 저장하지 않는다(별점과 정렬 기준을 바꾼다). 200자 넘는 태그 제외, 새 태그 합계 16KB·제목 500자·요약 8KB(`PluginResultFilter`). 이미 있던 태그는 건드리지 않는다.

### M-6. 앱 잠금과 API 키의 빈틈 (검토 L4·L5·L6·L10)
- **L4**: 유예 시간을 벽시계로 재서 기기 시각을 되돌리면 잠기지 않았다. → `SystemClock.elapsedRealtime()`(시계는 `AppLock` 생성자로 주입).
  같이 고침: 유예 안에 돌아온 뒤 `backgroundedAt`이 남아, 나중에 테마·언어 변경으로 Activity가 다시 만들어지면(중지 신호 없이 시작) 갑자기 잠겼다. 돌아올 때 지운다.
- **L5**: 잠금이 풀린 기기를 잠깐 쥔 사람이 설정에서 API 키를 보고 잠금을 끌 수 있었다. → 저장된 키는 입력란에 넣지 않는다. 입력 중인 키도 `rememberSaveable`이 아니라 `remember`다(저장 상태는 평문으로 시스템에 넘어간다).
  "앱 잠금" 끄기와 "최근 앱 화면에서 숨기기" 끄기는 `confirmIdentity`를 거친다. 잠금 화면과 같은 규칙이다: **인증할 수 없는 기기(화면 잠금을 없앰)에서는 묻지 않고 통과** — 잠금을 끄지 못하고 갇히는 일이 없어야 한다.
- **L6**: 앱 잠금이 켜져 있으면 최근 앱 미리보기를 가린다. API 33+는 `setRecentsScreenshotEnabled(false)`라 스크린샷은 된다. 그 아래에는 방법이 `FLAG_SECURE`뿐이라 스크린샷도 막힌다.
- **L10**: `MainActivity`는 런처라서 exported다. Navigation은 그래프를 처음 만들 때 시작 인텐트를 읽는다(`NavController.checkDeepLinkHandled` → `handleDeepLink(activity.intent)`).
  - extra `android-support-nav:controller:deepLinkIds`(int 배열)가 있으면 그 목적지를 연다. `…:deepLinkArgs`, `…:deepLinkExtras`는 인자다. 목적지 id는 라우트에서 계산되는 값이라 다른 앱이 맞힐 수 있다.
  - 인텐트의 data URI는 `addDeepLink`로 등록한 것하고만 비교한다. 타입 안전 라우트가 내부에 만드는 주소는 외부 인텐트와 비교하지 않는다고 소스 주석에 적혀 있고, 이 앱은 등록한 것이 없다.
  - 출처: androidx-main의 `NavController.android.kt`·`NavDestinationImpl.kt`(2026-12-24). 거기에는 호출자를 확인하는 `shouldTrustIntent`도 있는데, 우리가 쓰는 **2.9.0에도 있는지는 확인하지 못했다**(Google Maven 차단). 있든 없든 막히도록 고쳤다.
  - 해결: `onCreate`의 첫 줄에서 extra 전체와 data를 버린다. 이 Activity는 입력을 받지 않는다. 런처·설치 확인·파일 선택에서 돌아올 때는 새 인텐트가 없다(기존 Activity가 재개된다).
    `replaceExtras(null)`은 extra를 풀지 않으므로 이상한 Parcelable로 시작을 죽일 수도 없다.
  - 앞으로 알림이나 바로가기로 화면을 열게 되면, 여기서 우리 쪽 extra만 골라 읽은 뒤 버리도록 바꿔야 한다.

### M-7. 리더 흐름 (B2)
- **키 반복과 빠른 연타**: 끝에서 방향키를 누르고 있으면 책을 몇 권씩 건너뛸 수 있었다. `ReaderKeyPress.repeat`(`KeyEvent.repeatCount > 0`)로 구분해 반복은 끝에서 무시한다.
  빠른 연타도 문제다. 넘김 애니메이션 동안 누른 입력은 `SharedFlow`에 줄을 서므로, 마지막 쪽에 닿은 뒤 남은 입력이 "끝에서 더 넘기기"로 처리된다. → 입력에 시각(`PageStep.at`)을 붙이고, 마지막 넘김이 끝나기 전에 누른 것은 버린다.
- **앞으로 넘겼는지 판별**: `onPageChanged`만 보면 슬라이더 점프와 구분되지 않는다. 넘김 모드는 점프 목적지 슬롯(`jumpSlot`)을 기억해 뺀다. 연속 모드는 긴 쪽 하나가 화면 몇 개분이라 쪽 번호가 늦게 바뀌므로 스크롤을 직접 본다.
- **웹툰의 끝**: 마지막 쪽의 크기를 모르는 동안은 임시 줄이라 `canScrollForward`가 false여도 끝이 아니다(§I-15). 그때는 끝으로 치지 않는다.
- **제목 → 상세 → 다시 읽기**: 리더가 둘이 되면 아래 리더의 `onCleared`가 옛 쪽을 덮어쓴다(§I-10의 마지막 항목과 같은 결함). 스택에서 빼는 것과 "이미 저장된 쪽은 다시 쓰지 않음"을 함께 둔다.
- 제목만 누를 수 있게 한 이유: 제목과 "3 / 40"을 한 덩어리로 묶으면 접근성 트리에서 쪽 번호 글자가 사라질 수 있어 `scripts/smoke`가 쪽을 못 읽는다.

### M-8. 서버 검색 문법: 큰따옴표는 "정확히 같은 제목"이다 (B3)
- 출처: LANraragi `dev`의 `lib/LANraragi/Model/Search.pm`(2026-12-24). 검색어는 쉼표로 나뉘고, 따옴표로 감싸거나 `$`로 끝나면 **정확히 일치**(제목은 전체가 같아야 함), 아니면 제목·태그의 부분 일치다.
  `?`·`_` = 아무 글자 하나, `*`·`%` = 여러 글자, 앞의 `-` = 제외. 역슬래시 이스케이프는 없다.
- 그래서 앱이 만든 검색어에 제목을 넣을 때는 따옴표로 감싸지 말고 특수 문자를 `?`로 바꾼다(`SeriesTitle.searchTerm`).
- 테스트 컴파일 오류(커밋 aa29ddd): `id in concurrentHashMap`은 Kotlin이 거부한다(`contains`가 Java에서는 값을 찾는다). `containsKey`를 쓴다.
- 정규식 주의: Android의 정규식(ICU)에서 `\d`는 다른 문자권의 숫자도 뜻해 `toDouble()`이 실패할 수 있다. JVM 단위 테스트로는 드러나지 않는다. `[0-9]`를 쓰고, 문자 집합 안의 `[ ] { } -`는 이스케이프한다.

### M-9. 읽고 서재로 돌아오면 카드가 옛 진행률·신규 표시 그대로임 (F8), 상세에서 별점을 누르면 맨 위로 튐 (F11)
- F8 원인: 서재 목록은 받은 그대로 들고 있다. 전체를 다시 받으면 순서와 자리가 바뀌므로 그 책 하나만 다시 읽는다.
- **시점이 중요하다.** 화면이 돌아온 순간 읽으면 아직 옛 값이다. 전환 애니메이션이 끝나야 리더의 `onCleared`가 불리고, 그때 마지막 쪽을 서버에 보낸다. 그래서 "보낸 뒤 알림"(`Deps.onClosed` → `ChangedArchives`)으로 하고,
  서재는 그 알림을 화면에 있는 동안 계속 듣는다. 느린 망에서는 카드가 몇 초 뒤에 바뀔 수 있다.
- F11 원인: 변경이 성공하면 `load()`를 다시 불러 화면 전체가 로딩 표시로 바뀌었다가 새로 그려졌다. → 값만 교체.
- 스낵바 문구는 `finally`에서 **그 문구일 때만** 지운다(`consumeMessage(shown)`). 무조건 지우면, 새 문구가 오면서 이전 효과가 취소될 때 새 문구까지 지운다.

### M-10. 빠른 메뉴·카테고리·검색창 (B4)
- **자동완성 칩을 누르면 커서가 글자 중간에 남음(F13)**: 문자열만 넘기는 입력란은 커서를 스스로 정한다. → `TextFieldValue`로 바꾸고 앱이 넣은 글자는 커서를 끝에 둔다.
  함정: 화면의 `state`는 ViewModel보다 한 프레임 늦다. 늦은 글자를 입력란에 되돌려 넣으면 빠르게 친 글자가 사라지고 한글 조합이 끊긴다. 비교는 항상 `vm.state.value`(최신)와 하고, 다를 때만 덮어쓴다.
- **"완독으로 표시"의 실행 취소를 누를 수 없음**(코드 검토): 시트가 별도 창이라 스낵바를 덮는다. → 완독 표시는 시트를 닫고 시작한다.
- **기록이 없던 책의 완독 취소**: 만든 행을 지울 때 보통의 "기록에서 삭제"를 쓰면 툼스톤이 남아, 동기화가 다른 기기에서 읽던 기록을 지운다. → 툼스톤 없이 지운다. 취소하기 전 몇 초 사이에 동기화가 돌았다면 완독 행이 파일에서 되돌아올 수 있다(드묾).
- **북마크 카테고리를 목록에서 빼는 이유**: 같은 것을 바꾸는 길이 둘이면 하트(메모리의 집합)와 어긋난다. 어느 것이 북마크인지는 `favorites.refresh(목록)`으로 먼저 알아낸다. 그 요청이 실패하면 이번에는 목록에 섞여 보일 수 있다.
- 서버의 "완독 숨김"은 100%가 아니라 **85% 초과**다(`Search.pm`). 무작위에서 구서버가 이 조건을 무시할 때를 대비해 앱도 같은 기준으로 거른다(`countsAsRead`).

### M-11. 다른 쪽에 갔다 돌아와 바로 닫으면 그 다른 쪽이 저장된 채 남음 (출시 전 검토 BLOCKER, 묶음 B가 만든 결함, 배포 전)
- 증상: 5쪽이 저장된 뒤 슬라이더로 100쪽에 0.7초 넘게 있다가 5쪽으로 돌아와 0.7초 안에 닫으면 기록이 100쪽으로 남는다. 그 쪽이 마지막이면 완독으로 처리되어 이어 읽기 줄에서 빠지고 처음부터 열린다.
- 원인: "이미 저장된 쪽은 닫을 때 다시 쓰지 않음"(§M-7)의 `savedPage`를 저장이 **전부 끝났을 때만** 바꿨다. 100쪽은 기기에는 쓰였지만 서버 전송이 실패·취소되어 `savedPage`가 5로 남았고, 닫을 때 "5는 저장됨"으로 건너뛰었다.
- 해결: `savedPage`는 "저장이 다 끝났고 **그 뒤로 아무 일도 없던** 쪽"이다. 쓰기 직전과 쪽이 바뀔 때 `progressChanged()`가 null로 되돌린다. 함께 막은 경로:
  - 읽기 방향을 바꿀 때의 저장은 쪽을 넘겨도 취소되지 않아, 느린 저장이 새 저장보다 늦게 끝날 수 있다 → 순번(`progressChanges`)이 그대로일 때만 저장됨으로 친다.
  - 기기 쓰기가 실패해도(저장 공간 부족) 서버 전송만 되면 저장됨으로 치던 것 → 둘 다 성공해야 한다.
  - 동기화가 행을 바꾼 뒤 이 리더에서 쪽을 넘겼다 돌아온 경우, 재추출로 쪽 수가 바뀐 경우 → 다시 저장한다. 넘긴 적이 없으면 동기화로 온 새 행을 그대로 둔다.
- 재발 방지: `ReaderViewModelInitTest`의 `rule 10…`. "이미 했으니 건너뛴다"는 표시는 일을 **시작하기 전에** 지우고 끝난 뒤에 세운다.

### M-12. 마지막 권 다음에 방금 읽은 앞 권을 제안함, 끝 카드의 별점을 잘못 누름 (출시 전 검토, 배포 전)
- 증상 1: 최신순 목록 [5권, 4권, 3권…]에서 "다음 권"으로 5권까지 가면 끝 카드가 "다음 작품: 4권"을 제안한다. 두 번 누르면 다 읽은 4권이 1쪽부터 열리고 진행률이 내려간다.
- 원인: 다음 권이 없을 때 쓰는 목록은 읽는 순서를 모른다. 목록에서 뒤에 있다고 다음 권이 아니다.
- 해결: `NextArchiveResolver.fromQueue`가 같은 시리즈의 이번 권 이하(`SeriesTitle.isPrecededBy`)와 묶음에서 앞에 있던 책을 건너뛴다. 목록에서 앞쪽으로 넘어갈 때는 떠난 책을 목록에서 뺀다(`queueWith`).
  앞 권은 대부분 제목 검색 결과에서 이미 보았으므로 권마다 요청하지 않는다. 남는 것이 없으면 틀린 책 대신 아무것도 제안하지 않는다.
- 증상 2: 끝 카드는 "다음"을 누른 손가락 아래에 나타난다. 우철·세로·웹툰에서 두 번째 탭이 별(서버의 `rating:N`이 바뀜)이나 ✕에 떨어질 수 있었다.
- 해결: 카드가 나타난 뒤 0.6초(`END_CARD_GUARD_MS`) 동안 별과 ✕를 끈다. 그 사이 카드 위의 탭은 버린다("다음"으로 치지 않음: 더 단순하고, 별을 누르려던 탭이 책을 넘기지 않는다). 카드(`Surface`)가 탭을 막아 아래 그림으로도 가지 않는다.

### M-13. 출시 전 검토에서 고친 그 밖의 것 (배포 전)
- **취소를 실패로 처리**: `PageOverviewViewModel.load()`·`FavoritesRepository.refresh()` 등이 `CancellationException`을 삼켜, 취소된 뒤에도 오류 표시나 다음 요청으로 이어졌다. → 먼저 다시 던진다.
  suspend 호출에는 `runCatching` 대신 `runCatchingCancellable`(`data/Cancellation.kt`)을 쓴다.
- **웹툰에서 좁은 GIF가 오류**: 줄 종횡비 상한(§M-4) 때문에 300×2000 같은 그림도 띠로 나뉘었는데 `BitmapRegionDecoder`는 GIF를 못 읽는다. → 높이가 2048px 이하면 나누지 않는다.
  상한보다 좁은 그림은 `ContentScale.Fit`으로 가운데에 전체를 보여 준다(`FillWidth`면 아래가 잘린다). 2048px보다 긴 GIF는 예전부터 웹툰 모드에서 열리지 않는다.
- **"모바일 데이터라 받지 않았습니다"가 Wi-Fi에서도 나옴**: 종량제 판별은 VPN을 켠 Wi-Fi에서도 참일 수 있고, 연결이 바뀌어도 저절로 받지 않는다. → "데이터 요금이 부과될 수 있는 연결"로 쓰고 무엇을 눌러야 받는지 적는다.
- **빠르게 두 번 누르면 리더가 두 번 열림**: 상세의 `openReader`는 `popUpTo<ReaderRoute>`라 `launchSingleTop`이 있어도 방금 연 리더를 닫고 다시 연다. → 화면이 `RESUMED`일 때만 연다(`ifResumed`).
- **새 카테고리 만들기가 실패하면 이름이 사라지고 안내가 창 뒤에 가려짐**: → 성공했을 때만 이름을 지우고, 실패는 창 안에 적는다(`PickerState.failure`). 창을 닫은 뒤의 실패만 스낵바로.

## H. 전체 코드 검토(2026-10-22, v0.1.7)에서 찾아 고친 결함

### H-1. 양면 보기에서 탭/키 "다음"이 같은 자리에서 멈춤, 마지막 짝의 마지막 페이지에 도달 못 함 (HIGH)
- 원인: `navigate()`가 `현재 페이지 + 1`로 점프했는데, 양면 슬롯 [1,2]에서 현재 페이지는 1 → 2는 같은 슬롯이라 페이저가 안 움직이고 계속 2를 요청.
  마지막 슬롯 [n-2,n-1]에선 n-1이 보고되지 않아 끝 카드·다음 작품·완독 처리도 안 됨.
- 해결: 넘김 모드는 **슬롯 단위 ±1 `stepEvents`**, 범위를 넘으면 `onPastEdge`(다음 작품/메뉴). 마지막 슬롯은 마지막 페이지를 보고.

### H-2. "다음 작품" 전환 후 새 리더의 키·밝기·화면 켜짐이 풀림 (HIGH)
- 원인: NavHost 크로스페이드 때문에 **새 리더의 효과가 먼저 시작되고 옛 리더의 onDispose가 나중에** 실행되어 `active=false`, 밝기·켜짐 해제를 덮어씀.
- 해결: `ReaderKeyEvents.enterReader/exitReader` ref-count로 마지막 리더가 나갈 때만 창 복구. 설정별 효과는 값만 쓴다(끄는 값 포함).
  키 이벤트는 최신 세션 id만 처리(전환 중 Esc 두 번 처리 방지).

### H-3. 상세 화면 "이어 읽기"가 옛 페이지로 진행률을 되돌림 (HIGH)
- 원인: 상세 VM은 리더가 열린 동안 백스택에 남아 `localPage`가 갱신되지 않음 → 돌아와 다시 누르면 옛 페이지를 **명시 요청**, 700ms 뒤 저장·서버 PUT.
- 해결: 이어 읽기는 `-1`(리더가 로컬/서버 중 최신을 고름), 상세 화면은 resume 때 진행률을 다시 읽어 라벨 갱신.

### H-4. 웹툰/가로 연속에서 짧은 마지막 페이지가 "현재"가 되지 않음 → 끝 카드·완독 안 됨
- 해결: `canScrollForward == false`면 마지막 페이지를 보고.

### H-5. 웹툰 길게 누르기가 엉뚱한 페이지(공유·저장·**썸네일 지정**)를 고름
- 원인: `pointerInput(Unit)` 클로저가 첫 구성의 `items`를 붙잡음 → 타일 분할 후 행↔페이지 대응이 어긋남.
- 해결: `rememberUpdatedState`로 최신 목록·콜백을 읽음(웹툰·가로 연속 모두). 탭 존 판정도 최신 설정/모드를 VM·설정 StateFlow에서 직접 읽게 함.

### H-6. 서재 새로고침 취소가 가짜 오류 스낵바를 띄움 / 이전 검색의 다음 페이지가 섞임
- 원인: `catch (e: Exception)`이 `CancellationException`까지 잡음, 성공 시 `error`를 안 지움, `loadMore` 작업을 추적·취소 안 함.
- 해결: 취소는 다시 던지고, 성공 시 오류 지움, `refresh()`가 `loadMore`를 취소, 결과 도착 시 질의가 바뀌었으면 버림, 최신 목록에 합침.

### H-7. 즐겨찾기 첫 토글이 서버의 기존 북마크 연결을 빈 카테고리로 바꿔버릴 수 있음
- 원인: 링크 정보를 아직 못 읽었을 때(`categoryId == null`)도 "없음"으로 보고 새 카테고리를 만들어 연결.
- 해결: 로드 전이면 서버에 먼저 물어보고, 서버가 "없음"을 확인했을 때만 생성(조회 실패는 예외).

### H-8. 동기화가 같은 기기에서 지운 기록·검색어를 되살림
- 원인: 지운 행은 로컬에 없고 파일엔 있어 "새 행"으로 다시 들어옴, 검색어는 합집합.
- 해결: Room v4 `history_tombstone`(삭제 시각, 90일 보관) + 파일의 `deletedProgress`. 삭제 이후 다시 읽은 행만 살아남음. 검색 기록은
  `searchesChangedAt` 기준 최신 목록이 이김(지우기도 전파).

### H-9. 앱 잠금이 열려 있던 시트/다이얼로그 아래로만 깔림(우회 가능), 시작 시 업데이트 다이얼로그가 잠금 위로 뜸
- 해결: 잠금 화면을 **전체 화면 Dialog 창**으로(나중에 뜬 창이라 시트·다이얼로그 위, 뒤로 가기 삼킴), 잠금 중 자동 업데이트 다이얼로그 억제,
  인증 요청은 잠금마다 한 번(재개 때마다 다시 띄우면 취소 직후 또 뜨는 문제).

### H-10. 색 필터가 Android 9(API 28)에서 페이지를 회색으로 덮음
- 원인: Compose `BlendMode.Saturation/Multiply`는 API 29+ 전용, 미만에선 SrcOver로 대체되어 불투명 사각형을 그림.
- 해결: `saveLayer(paint = ColorMatrix 필터)` 레이어에 콘텐츠를 그림(전 버전 동작). 흑백 = 채도 0, 세피아 = 표준 세피아 행렬, 따뜻하게 = G·B 감쇠.

### H-11. "평문 HTTP 허용"이 동기화되어 LAN(http) 기기의 연결이 끊길 수 있음
- 해결: 기기별 설정으로(동기화 제외).

### H-12. (LOW) 조용한 자체 업데이트가 항상 확인을 띄움, 진행률 쓰기 경합, 줌 직후 가로 위치
- `UPDATE_PACKAGES_WITHOUT_USER_ACTION` 권한(일반, API 31+)이 없으면 `USER_ACTION_NOT_REQUIRED`가 무시됨 → 매니페스트에 추가.
- 진행률 저장을 UPDATE 우선 트랜잭션으로(작품별 읽기 방향을 덮지 않음), 동기화 가져오기는 트랜잭션 안에서 더 최신일 때만 씀.
- 웹툰 줌 직후 넓어진 레이아웃 전에 가로 스크롤하면 0으로 잘림 → 한 프레임 기다린 뒤 이동.

## G. 리더 이미지 파이프라인 (v0.1.2, 페이지 치수 캐시·웹툰 타일링)

### G-1. Coil 3 디스크 캐시에서 원본 파일 꺼내기
- `imageLoader.diskCache?.openSnapshot(key)`의 키는 네트워크 페처가 쓴 **페이지 URL 문자열 그대로**(`diskCacheKey` 미지정 시).
  `Snapshot.data`(okio Path)는 스냅샷을 닫기 전까지만 유효하므로 `snapshot.use { decode(it.data.toFile()) }` 안에서 디코딩한다.
- 캐시에 없으면 `DiskOnlyDecoder`(디코딩 안 함) 요청을 `imageLoader.execute()`로 **동기 실행**한 뒤 다시 연다. `enqueue`는 완료를 기다리지 않는다.
- `diskCache`/`openSnapshot`은 `@ExperimentalCoilApi` → `@OptIn` 필요.

### G-2. `BitmapRegionDecoder.newInstance` 오버로드
- API 31+: `newInstance(InputStream)`(비추천 아님). 그 미만: `newInstance(String path, Boolean)`(31에서 deprecated) → SDK 분기 + `@Suppress("DEPRECATION")`.
- 영역 Rect는 디코더의 `width/height`로 클램프해야 한다(치수 캐시와 실제 파일이 다를 수 있음). 쓰고 나면 `recycle()`.

### G-3. LazyColumn 행이 바뀌어도 스크롤이 튀지 않게 하기
- 크기를 모르는 행(Pending)이 실제 행(Whole/Tile 0)으로 바뀔 때 **key가 같아야** 첫 보이는 항목 앵커가 유지된다 (`"${page}_0"`).
  key가 바뀌면 LazyColumn은 인덱스로 되돌아가 위치가 흔들린다.
- 치수를 읽는 동안 Coil에 실제 이미지를 요청하지 않는다(자리표시만). 치수 조회가 파일을 디스크 캐시에 받아두므로 이후 Coil 로드는 즉시다.

### G-4. 양면 보기에서 페이저 인덱스 ≠ 페이지 인덱스
- 치수가 도착하거나 회전하면 묶음(spread) 목록이 바뀌어 같은 페이지의 슬롯 번호가 달라진다. `LaunchedEffect(spreads)`에서
  현재 **페이지**가 든 슬롯으로 `scrollToPage`한 뒤 `snapshotFlow { pagerState.currentPage }`를 다시 수집한다. 슬롯이 바뀌어도
  현재 페이지가 그 슬롯 안에 있으면 currentPage를 바꾸지 않아야 진행률이 흔들리지 않는다.
- 페이저 `key`는 슬롯의 페이지 목록(`"3_4"`)으로 두어 재묶음 시 콘텐츠가 올바른 슬롯에 다시 붙게 한다.

### G-5. 웹툰 레이아웃 줌 — 재앵커와 제스처 분리
- 너비 배율을 바꾸면 모든 행 높이가 비율대로 변한다 → `scrollToItem(firstIndex, offset×ratio + centerY×(ratio−1))`로 뷰포트 중심을
  유지한다. 인덱스+오프셋은 다음 측정에서 적용되므로 재레이아웃 전에 호출해도 된다.
- `transformable(canPan = { false })`로 핀치만 받고, 가로 이동은 `horizontalScroll`, 세로는 LazyColumn이 처리한다. `detectTransformGestures`는
  한 손가락 이동까지 소비해 세로 스크롤을 막으므로 쓰지 않는다. 더블 탭은 `detectTapGestures(onDoubleTap)`.

### G-6. 색 필터를 API 28에서도: RenderEffect 대신 블렌드
- `Modifier.graphicsLayer(renderEffect=…)`의 ColorFilter 효과는 API 31+. 대신 `graphicsLayer(compositingStrategy = Offscreen)`으로
  오프스크린 합성 후 `drawWithContent { drawContent(); drawRect(Color.Gray, blendMode = BlendMode.Saturation) }` → 흑백.
  Multiply로 따뜻한 색을 곱하면 세피아/블루라이트 감소. Offscreen 없이 Saturation 블렌드를 쓰면 배경(검정)과 섞여 결과가 달라진다.
- 밝기는 `window.attributes.screenBrightness`를 바꾸는 것이라 시스템 밝기 설정은 건드리지 않는다. 나갈 때 `BRIGHTNESS_OVERRIDE_NONE`로 복구.

### G-7. "다음 작품" 전환은 pop + navigate가 아닌 popUpTo inclusive
- `navigate(ReaderRoute(next)) { popUpTo<ReaderRoute> { inclusive = true } }`로 현재 리더를 백스택에서 빼고 새 리더를 넣어야 뒤로 가기가
  상세/서재로 바로 돌아간다. ViewModel key가 `reader_$arcId`라 새 리더는 새 VM을 만들고, 이전 VM의 `onCleared`가 진행률을 저장한다.

### G-8. 페이지 썸네일: no_fallback 없이 부르면 자리표시가 캐시된다
- `GET /api/archives/{id}/thumbnail?page=N`은 썸네일이 아직 없으면 **자리표시 이미지(200)** 를 준다 → Coil이 그 URL로 디스크 캐시에 저장해
  나중에 진짜 썸네일이 생겨도 계속 자리표시가 보인다. `no_fallback=true`는 대신 202 + JSON을 준다(2xx라 Coil 페처가 본문을 캐시에 쓴 뒤
  디코딩에서 실패). 그래서 ① 격자를 열면 `POST …/files/thumbnails`로 생성 작업을 걸고 minion 완료를 기다린 뒤에만 URL을 쓰고,
  ② 디코딩 실패 시 `PageImageStore.evict(url)`로 디스크·메모리 캐시에서 지운다.

### G-9. SAF 동기화 파일
- `ActivityResultContracts.CreateDocument/OpenDocument`로 받은 URI에 `takePersistableUriPermission(READ|WRITE)` — 이걸 안 하면 앱 재시작 후
  SecurityException. 쓰기는 `openOutputStream(uri, "wt")`(잘라내기), 일부 제공자는 "w"만 받으므로 대체 시도.
- Google Drive 등 클라우드 제공자는 파일 반영이 늦을 수 있다(오프라인 캐시). 병합이 마지막 쓰기 승리라 늦게 도착한 쪽도 안전하게 합쳐진다.
- JUnit 테스트 메서드 이름(백틱)에 `;`를 넣으면 `Name contains illegal characters` 컴파일 오류(JVM 이름 제약).

### G-10. BiometricPrompt 조합과 FragmentActivity
- `BiometricPrompt`는 `FragmentActivity`가 필요 → `MainActivity : FragmentActivity()`(ComponentActivity 하위라 `setContent`·`enableEdgeToEdge` 그대로).
- 허용 인증 조합: `BIOMETRIC_STRONG | DEVICE_CREDENTIAL`은 API 28~29에서 **미지원**(IllegalArgumentException). `BIOMETRIC_WEAK | DEVICE_CREDENTIAL`은 전 버전 지원.
  DEVICE_CREDENTIAL을 넣으면 `setNegativeButtonText`를 쓰면 안 된다(예외).
- 라이브러리가 `USE_BIOMETRIC`·`USE_FINGERPRINT`(일반 권한, 사용자 허락 불필요)를 매니페스트에 병합한다.

### G-11. 자동 스크롤과 사용자 드래그
- 자동 스크롤을 프레임마다 `scrollBy`를 따로 부르면 사용자 플링과 번갈아 싸운다. `listState.scroll(MutatePriority.Default) { 루프 }` 한 블록으로 돌리면
  사용자 드래그(UserInput, 더 높음)가 블록을 `CancellationException`으로 끊는다 → 코루틴이 살아 있으면(`isActive`) 잡고 `isScrollInProgress == false`를 기다려 재개.
