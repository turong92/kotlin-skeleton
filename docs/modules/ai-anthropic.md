# ai-anthropic

[ai](ai.md) 의 Anthropic(Claude) 어댑터. Messages API 의 구조화 출력을 한 번 부른다.

- **모델 기본값은 없다.** 값 · 능력 · 은퇴 날짜가 모델마다 달라 앱이 고른다. 키가 있는데 모델이 비면 기동이 실패한다.
- **온도는 보내지 않는다.** 이 API 버전(`2026-10-21`)이 온도를 400 으로 거절한다. `AiRequest.temperature` 를 줘도 무시된다.
- 스키마를 더 엄하게 본다. 모든 객체에 `additionalProperties: false` 가 있어야 하고 `oneOf` · `not` · 재귀 · 숫자 범위(`minimum` …) · 배열 제약(`maxItems` · `uniqueItems` · 2 이상의 `minItems` — 되는 것은 `minItems` 0 · 1 뿐) · `nullable` 은 `HTTP_STATUS` 400 이다. null 을 받는 enum 은 `anyOf` 로 나눈다. `minLength` · `maxLength` 는 받기만 하고 지키지 않는다.
- 스키마는 공급자가 24시간까지 저장해 둔다 — 개인정보를 넣지 않는다.
- 답 길이 상한에는 생각 토큰도 들어간다.
- 끊긴 연결에서도 다시 보내지 않는다(돈이 두 번 들지 않게). 오류 본문은 받지 않고 연결을 끊으며, 상태 코드와 `retry-after` · `x-should-retry` 만 결과에 싣는다. 지출 상한의 429 에는 `retry-after` 가 없다. 400 · 402 는 지출 상한이나 잔액 때문일 수도 있으니 콘솔에서 확인한다.

공식 문서: [구조화 출력](https://platform.claude.com/docs/en/build-with-claude/structured-outputs) · [스키마 규칙](https://platform.claude.com/docs/en/build-with-claude/structured-outputs/schema-rules) · [멈춘 이유](https://platform.claude.com/docs/en/build-with-claude/handling-stop-reasons) · [오류](https://platform.claude.com/docs/en/api/errors)

프로젝트 여럿([multi-project](../multi-project.md)): 키 · 모델은 앱 전체 하나다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:ai-anthropic"))` |
| 함께 오는 모듈 | `ai`, `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.ai-anthropic` — [docs/config/modules/ai-anthropic.yml](../config/modules/ai-anthropic.yml) |
| 기본 동작 | 꺼짐. `api-key` 와 `model` 을 넣으면 켜진다. |
| 부팅에 필요한 것 | 없음. 켤 때 Anthropic API 키 · 모델 이름과 인터넷이 필요하다. |
| 교체 지점 | `AnthropicAiProvider` |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 |
| 테스트 | `modules/ai-anthropic/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
