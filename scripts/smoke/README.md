# 리더 런타임 점검 (`scripts/smoke`)

CI는 컴파일·단위 테스트·린트까지만 본다. v0.1.7은 그 상태로 리더를 열면 죽는 채 배포됐다(TROUBLESHOOTING §I-1).
이 도구는 **R8이 적용된 릴리스 APK**를 에뮬레이터에서 실제로 돌리고, 매 단계 크래시 버퍼를 확인한다. 릴리스 태그 전에 돌린다.

구성: `mock_lrr.py`(모의 LANraragi, 18개 작품) · `ui.py`(adb·화면 덤프) · `rii.py`(게스트 `uinput`으로 만드는 가상 Rii 키보드·마우스) · `smoke*.py`(시나리오) · `run.py`(실행) · `boot.ps1`(부팅).

## 처음 한 번
```powershell
pip install pillow
sdkmanager "system-images;android-34;google_apis;x86_64" "emulator" "platform-tools"
avdmanager create avd -n lrr-tablet -k "system-images;android-34;google_apis;x86_64"
```
`%USERPROFILE%\.android\avd\lrr-tablet.avd\config.ini`에서 `hw.lcd.width=2560`, `hw.lcd.height=1600`, `hw.lcd.density=320`, `hw.keyboard=no`로 바꾼다.
`adb root`가 필요하므로 `google_apis` 이미지를 쓴다(`google_apis_playstore`는 안 된다).

## 실행
메모리가 빠듯한 PC에서는 Gradle과 에뮬레이터를 동시에 돌리지 않는다(TROUBLESHOOTING §F-7).
```powershell
.\gradlew.bat :app:assembleRelease "-PappVersionName=0.1.9"
.\gradlew.bat --stop
Start-Process python -ArgumentList "-X","utf8","scripts\smoke\mock_lrr.py"
.\scripts\smoke\boot.ps1
$env:ANDROID_ADB_SERVER_PORT = "5099"
adb -s emulator-5560 install -r app\build\outputs\apk\release\app-release.apk
cd scripts\smoke
python -X utf8 run.py setup
python -X utf8 run.py all
```
모의 서버 포트는 39300(`LRR_MOCK_PORT`로 바꿈)이다. 3000번은 Steam 같은 프로그램이 127.0.0.1에 잡고 있으면 그쪽이 응답한다.
로컬 빌드는 디버그 키로 서명되므로 다른 서명의 앱이 깔려 있으면 먼저 지운다.
결과는 끝에 `N/M passed`와 실패 목록으로 나오고, 스크린샷과 크래시 내용은 `out/`에 남는다. 크래시는 `app/build/outputs/mapping/release/mapping.txt`로 복원한다.

## 시나리오
| 이름 | 보는 것 |
|---|---|
| `race` | 캐시를 비운 첫 열람을 양면으로 반복, 서버가 같은 URL의 두 번째 응답을 늦춤. 크래시·중복 다운로드 수(§I-2) |
| `all_archives` | 모든 형식·크기 작품을 열고 넘기고 끝까지 |
| `keys` `touch` | 모든 단축키, 탭 존, 스와이프, 길게 누르기 |
| `rii` | 읽는 중 가상 Rii 연결·해제, 실제 키 이벤트, 오른쪽·왼쪽 클릭, 휠 |
| `interrupt` | 드래그 중 키, 키 애니메이션 중 드래그 뒤에도 넘김이 살아 있는지(§I-9) |
| `double_esc` `mouse_back` | 이중 pop(§I-10), 마우스발 BACK(§I-3) |
| `corrupt` | 잘린 파일·오류 페이지·빈 파일, 서버 복구 후 다시 시도(§I-11) |
| `modes` `rotate` `recreate` `background` | 읽기 방향 6종, 회전, Activity 재생성, 프로세스 종료 복원 |
| `webtoon` `huge` `extremes` | 타일링·줌·자동 스크롤, 큰 페이지 메모리(§I-5), 극단적 비율·16비트 PNG·GIF |
| `reader_flow` | 첫 넘김에 메뉴 숨김, 제목 → 상세 → 같은 쪽으로 복귀, 웹툰 끝 카드와 ✕ |
| `overview` `next_archive` `search` `sheet` | 전체 페이지, 다음 작품, 읽은 뒤 검색창, 뷰어 설정 시트 |
| `native_exit` `lock` | 네이티브 크래시 기록(§I-13), 앱 잠금 |
| `flaky` | 끊기는 망: 처음 두 요청이 503·연결 끊김이어도 서재·리더가 스스로 이어짐, 계속 실패하면 오류 + 다시 시도, 쓰기는 반복 안 함(§M-1). 다른 호스트로 넘기는 응답·페이지 주소는 그 쪽만 오류(§M-4) |
| `library_back` | 작품 300권: 깊이 스크롤 → 책을 읽고 돌아오기·검색·칩 뒤에 뒤로 가기 = 같은 자리(검색 요청 없음), 빠른 메뉴·카테고리, 다음 권(제목 번호·묶음 순서) |
| `scan` | 서재 칩 "새 파일 찾기"(+2권) → 배너 → 보기, 설정 → 서버 스캔·정리: 요청 거부(`success 0`) → 전체 재스캔(+3권) → 미태그 태깅(5건 중 2건 실패) → 썸네일·검색 캐시. 비밀번호 있는 서버는 모의 서버를 `LRR_MOCK_PASSWORD=1`로 띄워 확인. 모의 서버 상태를 바꾸므로 마지막에 돌리거나 서버를 재시작한다. `all`에 포함 안 됨 |
| `phone` | 폰 크기(1080×2340)로 주요 시나리오 재실행. `all`에 포함 안 됨 |
| `monkey` | 무작위 입력. 앱 설정을 바꿀 수 있어 끝나면 앱 데이터를 지우고 `setup`을 다시 한다. `all`에 포함 안 됨 |

## 이 도구로 못 보는 것
실제 갤럭시 탭과 Rii의 동작(특히 One UI의 마우스 보조 버튼 처리)은 `docs/TEST_CHECKLIST.md` §9i로 사람이 확인한다.
