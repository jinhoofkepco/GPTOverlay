# GptOverlayBar — DeepSeek 위임 계획

다른 앱 위에 뜨는 한 줄 바에서 [카테고리1][카테고리2][보내기][⚙]을 조작,
보내기 시 현재 화면을 캡처해서 ChatGPT WebView에 프롬프트+이미지를 주입하는 앱.

## 아키텍처 (모듈 구분 — 재사용/유지보수 목적)

```
GptOverlayBar/
├── app/            조립·진입점: MainActivity(권한 온보딩), SendCoordinator(파이프라인)
├── core-overlay/   오버레이 바: WindowManager 부착, 드래그               ← 재사용 가능
├── core-data/      카테고리/프롬프트 저장: DataStore(JSON) + Repository   ← 재사용 가능
├── core-capture/   MediaProjection 화면 캡처 (ForegroundService)          ← 재사용 가능
├── core-gateway/   ChatGPT WebView 게이트웨이 (JS 주입, 셀렉터 중앙관리)  ← 재사용 가능
└── core-debug/     온디바이스 로그(DebugLog) + 로그 뷰어 패널             ← 재사용 가능
```

모듈 간 의존은 인터페이스로만: `ScreenCapturer`, `PromptGateway`, `PromptRepository`, `OverlayVisibility`.
app 모듈만 전부 알고 조립한다.

보내기 파이프라인 (app/SendCoordinator):
바 숨김 → 캡처 → 바 복원 → 게이트웨이 패널 펼침 → 프롬프트+이미지 주입 → 전송

## 공통 머리말 (모든 DeepSeek 요청 맨 앞에 붙일 것)

```
프로젝트: ~/AndroidStudioProjects/GptOverlayBar (안드로이드 앱)
- Kotlin + XML Views (Compose 사용 금지), minSdk 26, targetSdk 35, AGP 8.7 안정판
- 멀티모듈: app, core-overlay, core-data, core-capture, core-gateway, core-debug
- 모듈 간 참조는 인터페이스로만. app이 조립 담당.
- 주요 동작·에러는 전부 DebugLog.d/e(tag, msg)로 기록
- [핀] 표시된 스니펫은 글자 그대로 사용, 임의 수정 금지
```

## 단계별 요청문 + 검증 체크리스트

(요청문 전문은 세션에서 생성한 것과 동일 — 아래 5단계)

1. 뼈대 + 오버레이 바 + 디버그 로그
2. 데이터 계층 + 설정 화면
3. 화면 캡처 (MediaProjection)
4. GPT 게이트웨이 (WebView 주입) — 셀렉터는 TRPG_webviewGPT에서 검증된 것 핀 고정
5. 통합 폴리시 (전송 상태, 셀렉터 헬스체크, 위치 저장)

검증된 셀렉터 (TRPG_webviewGPT MainActivity.kt:4282,4284 발췌):

- INPUT: `#prompt-textarea, [data-testid='prompt-textarea'], div[contenteditable='true'], .ProseMirror`
- SEND: `button[data-testid='send-button'], button[data-testid='composer-submit-button'], button[data-testid='composer-send-button'], button[aria-label='Send prompt'], button[aria-label='Send message'], button[aria-label='Send']`
