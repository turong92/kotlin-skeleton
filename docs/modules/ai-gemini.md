# ai-gemini

[ai](ai.md) 의 Gemini API 어댑터. `generateContent` 를 API 키로 한 번 부른다(Vertex AI 는 아니다).

- **모델 기본값은 없다.** 값 · 능력 · 은퇴 날짜가 모델마다 달라 앱이 고른다. 키가 있는데 모델이 비면 기동이 실패한다.
- 온도는 Gemini 3.6 Flash 이후 모델에서 오류 없이 무시된다.
- 답 길이 상한에는 생각 토큰도 들어간다. 짧은 일에 `TRUNCATED` 가 잦으면 상한을 올리거나 `thinking-level` 을 낮춘다. 받는 값이 모델마다 다르고, 안 받는 값이면 `HTTP_STATUS` 400 이다.
- 스키마의 `minLength` 같은 제약은 받기만 하고 지키지 않는다 — 앱이 검사한다.
- 토큰의 출력에는 생각 토큰을 더해 준다.
- 끊긴 연결에서도 다시 보내지 않는다(돈이 두 번 들지 않게). 오류 본문은 받지 않고 연결을 끊으며 상태 코드만 남긴다. 공식 문서에 `retry-after` 언급이 없으니 `retryAfter` 는 비어 있다고 보고 간격을 늘려 가며 부른다.
- 아래 「구조화 출력」 · 「생각 깊이」 페이지의 예제는 이 어댑터가 쓰지 않는 Interactions API 것이다. 필드 이름은 `generateContent` 쪽을 본다. 거기에는 `thinkingLevel` 값이 대문자(`LOW`)로 적혀 있고, 소문자도 받는지는 실제로 불러 확인하지 않았다.

공식 문서: [generateContent](https://aistudio.google.com/api-reference/generate-content) · [구조화 출력](https://aistudio.google.com/docs/structured-output) · [생각 깊이](https://aistudio.google.com/docs/thinking)

프로젝트 여럿([multi-project](../multi-project.md)): 키 · 모델은 앱 전체 하나다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:ai-gemini"))` |
| 함께 오는 모듈 | `ai`, `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.ai-gemini` — [docs/config/modules/ai-gemini.yml](../config/modules/ai-gemini.yml) |
| 기본 동작 | 꺼짐. `api-key` 와 `model` 을 넣으면 켜진다. |
| 부팅에 필요한 것 | 없음. 켤 때 Gemini API 키 · 모델 이름과 인터넷이 필요하다. |
| 교체 지점 | `GeminiAiProvider` |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 |
| 테스트 | `modules/ai-gemini/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
