# SkyPhone 1.0

음성 또는 텍스트 명령으로 AI가 Android 화면을 이해하고 조작하도록 돕는 접근성 기반 에이전트 앱입니다.

## 주요 기능
- 플로팅 버튼과 명령 패널
- 음성 인식 및 텍스트 명령
- 화면 요소 분석 및 선택적 스크린샷 전송
- 탭, 스크롤, 텍스트 입력, 앱 실행 등 자동화
- 민감한 작업 확인 및 단계 제한 옵션
- Google Gemini, OpenAI, OpenRouter, Ollama 등 OpenAI 호환 API 연결

## 빌드
GitHub Actions의 **Build APK** 워크플로를 실행하면 Debug APK를 생성하고 `skyphone-debug-apk` 아티팩트로 업로드합니다.

로컬 빌드에는 JDK 17, Android SDK, Gradle 8.7이 필요합니다.

```bash
gradle assembleDebug
```

APK 경로: `app/build/outputs/apk/debug/app-debug.apk`

## 최초 설정
1. 앱에서 접근성 설정을 열고 SkyPhone 서비스를 활성화합니다.
2. 음성 명령을 사용하려면 마이크 권한을 허용합니다.
3. AI 제공자, API 주소, API 키, 모델 이름을 설정하고 저장합니다.
4. 플로팅 버튼을 눌러 명령을 입력하거나 말합니다.

## 개인정보 및 안전
- 화면 정보와 스크린샷은 설정한 AI API 서버로 전송될 수 있습니다. 민감한 화면에서는 사용하지 마세요.
- API 키는 앱의 로컬 저장소에 보관됩니다.
- 결제, 구매, 전송, 삭제 등 민감한 동작은 실행 전에 내용을 확인하세요.
- 접근성 권한은 화면 읽기 및 조작에 사용되므로 신뢰할 수 있는 빌드만 설치하세요.

## 기술
- Kotlin
- Android AccessibilityService
- Android SpeechRecognizer / TextToSpeech
- OpenAI 호환 Chat Completions API
