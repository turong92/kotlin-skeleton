# ai

앱이 «지시 + 글(+그림) + JSON 스키마»를 주면 JSON 객체 하나나 이름 붙은 실패를 돌려주는 `AiClient`.
실제로 보내는 것은 어댑터([ai-gemini](ai-gemini.md) · [ai-anthropic](ai-anthropic.md))이고, 없으면 늘 「꺼짐」이다.
채팅 · 스트리밍 · 도구 호출 · 임베딩 · 그림 만들기는 없다.

```kotlin
val result = ai.answer(
    AiRequest(
        purpose = "inquiry-reply",                         // 공급자 · 상한 · 사용량을 나누는 고정 이름
        system = "문의에 답할 초안을 쓴다. …",                 // 앱이 쓴 지시만
        parts = listOf(AiPart.Text(inquiry.body)),          // 사용자가 쓴 글 · 그림만
        schema = mapOf(
            "type" to "object",
            "properties" to mapOf("reply" to mapOf("type" to "string")),
            "required" to listOf("reply"),
            "additionalProperties" to false,
        ),
        maxOutputTokens = 1500,
        timeout = Duration.ofSeconds(60),                   // 비우면 어댑터 설정
    ),
)
when (result) {
    is AiResult.Success -> result.json.path("reply").asString("")   // 길이 · 범위 · id 는 앱이 다시 검사한다
    is AiResult.Failure -> result.kind                              // retryable 이면 다시 해 볼 만하다
}
```

시간 상한은 요청의 `timeout` 이 이긴다. 어댑터 설정보다 길어도 그대로 쓴다 — 몰래 줄이면 청구된 답을 버리게 된다.

## 용도별 공급자

어댑터가 둘이면 `provider` 는 비우고 **모든 용도를 `purposes` 에** 적는다(권장). 빠뜨리거나 잘못 적은 용도는 다른 회사로 새지 않고 `DISABLED` 로 드러난다.

```yaml
skeleton:
  ai:
    provider: ""
    purposes:
      gemini: [inquiry-reply, translate]  # 공급자: [용도, …]
      anthropic: [effect-suggest]
```

- 그 공급자의 키가 비면 그 용도는 꺼짐이다. 다른 회사로 넘기지 않는다. 화면에서 버튼을 숨길지는 `ai.available("effect-suggest")` 로 본다.
- 없는 공급자 · 쓸 수 없는 용도 이름 · 두 번 적은 용도는 기동 실패. **용도 이름의 오타는 기동 때 잡지 못한다.** 앱은 코드의 용도 상수와 설정이 맞는지 시험으로 확인한다.
- `provider` 를 채우면 안 적은 용도(오타 포함)가 그 회사로 간다. 그런 용도가 처음 불릴 때 용도마다 한 번 INFO 로그를 남긴다.

## 실패

| 종류 | 뜻 | 다시 해 볼 만한가 |
|---|---|---|
| `DISABLED` | 어댑터가 없다 · 둘인데 고르지 않았다 · 키가 비었다. 보내지 않았다 | 아니오 |
| `LIMITED` | 앱의 `AiCallGate` 가 막았다(하루 상한 등). 보내지 않았다 | 아니오 |
| `TIMEOUT` | 시간 상한을 넘겼다. **공급자는 이미 청구했을 수 있다** | 예 |
| `NETWORK` | 연결 못 함(`connected` 가 거짓 — 청구될 리 없다) · 답 도중 끊김(청구됐을 수 있다) | 예 |
| `HTTP_STATUS` | 200 대가 아닌 상태(`status` 에 코드) | 408 · 409 · 429 · 5xx 만. 공급자가 `x-should-retry` 로 밝히면 그것을 따른다 |
| `REFUSED` | 공급자가 내용 때문에 답하지 않았다 | 아니오 |
| `TRUNCATED` | 답 길이 상한에서 끊겼다. 상한에는 모델이 생각에 쓴 토큰도 들어간다 | 아니오 — 상한을 올린다 |
| `BAD_SHAPE` | JSON 객체가 아니다 | 예 |
| `TOO_LARGE` | 응답 크기 상한을 넘었다 | 아니오 |
| `INTERNAL` | 우리 쪽 코드가 깨졌다. `AiCallGate` 가 던져 보내지 않은 것도 이것이다 — 상한 저장소가 죽은 것이 «한도를 다 썼다»로 보이지 않는다 | 아니오 |

429 는 잠깐의 속도 제한일 수도, 지출 상한일 수도 있다. 뒤의 것이면 다시 불러도 계속 실패하니 횟수를 정해 두고 다시 부른다.
공급자가 `retry-after` 를 초로 주면 `retryAfter` 에 담긴다(하루에서 자른다). 그보다 먼저 부르지 않는다. 없으면(`null`) 간격을 점점 늘린다.
`NETWORK` · `INTERNAL` 은 원인 예외의 클래스 이름만 경고 로그에 남는다(메시지는 남기지 않는다).

## 지킬 것

- **DB 트랜잭션 밖에서 부른다.** 답이 올 때까지 부른 스레드를 붙잡으므로, 안에서 부르면 DB 연결도 그동안 붙잡힌다. 읽기 → 커밋 → 부르기 → 새 트랜잭션에서 쓰기.
- **자동 재시도는 없다.** 부를 때마다 돈이 든다. 다시 부를지는 `retryable` 을 보고 앱이 정한다.
- **사용자가 쓴 글은 `parts` 에만** 넣는다. `system` 에 이어 붙이면 그 글이 지시로 먹힌다. 나눠 넣어도 완전히 막히지는 않으니, 답으로 권한 · 돈 · 삭제를 바로 움직이지 않는다.
- **개인정보 가리기는 앱 몫이다.** 이 모듈은 받은 글을 그대로 보낸다. 필요 없는 이름 · 메일 · 전화번호는 넣기 전에 뺀다. 스키마에는 절대 넣지 않는다 — 공급자가 저장해 두고 다시 쓴다.
- 프롬프트 · 답 · 키 · 공급자 오류 본문은 로그와 예외에 남지 않는다(DEBUG 에서도). 앱도 `result.json` 을 찍지 않는다. 예외는 하나 — 앱이 reactor-netty 의 wiretap 을 켜면 오간 내용이 그대로 찍힌다.
- 스키마는 공급자마다 받는 범위가 다르다. 모든 객체에 `additionalProperties: false` 와 `required` 를 적고, 길이 · 숫자 범위는 스키마 말고 앱에서 검사하면 둘 다에서 돈다.

## 상한과 사용량

이 모듈에는 끼우는 자리만 있다. 하루 한도와 사용량 저장은 [ai-usage-jdbc](ai-usage-jdbc.md) 를 넣는다.

- **막기 — `AiCallGate`**(빈 하나, 없으면 늘 허락). 보내기 직전에 요청 · 공급자 이름 · 모델을 받아 거짓을 돌려주면 `LIMITED`. **던져도 보내지 않는다**(`INTERNAL`) — 상한 저장소가 죽으면 AI 도 멈춘다. 둘 다 공급자도 사용량 훅도 부르지 않는다. `DISABLED` 인 호출은 묻지 않는다.
- **세기 — `AiUsageListener`**(여럿이면 모두). 보낸 호출마다(실패도) 용도 · 공급자 · 모델(답이 없으면 설정한 모델) · 토큰 · `maxOutputTokens` · 실패 종류 · 연결했는지(`connected`) · 걸린 시간을 받는다. 이미 보낸 뒤라 막지는 못한다. 던져도 답은 그대로 돌아가고 예외 종류만 로그에 남는다.
- 둘 다 부른 스레드에서 불리므로 짧게 끝낸다.
- **토큰 0 은 공짜가 아니라 «모름»이다.** `TIMEOUT` · `NETWORK` · `TOO_LARGE` 와 겉 JSON 이 깨진 `BAD_SHAPE` 는 청구됐는데 알 수 없는 것일 수 있다. 토큰을 지어내지 말고 «모름» 횟수로 따로 세고, 그런 호출까지 막으려면 호출 수 한도를 함께 둔다. `connected` 가 거짓이면 청구될 리 없다.

## 처리방침에 넣을 것

어댑터를 켜면 사용자의 글(과 그림)이 외부 AI 회사로 간다. 켜기 전에 처리방침에 적는다: 보내는 회사(Google LLC 또는 Anthropic, PBC) · 보내는 항목(예: 문의 내용과 첨부 그림) · 목적(예: 답변 초안 만들기) · 시점과 방법(기능을 쓸 때 네트워크로 전송) · 옮겨지는 나라 · 그 회사의 보관 기간과 문의처 · 거부하는 방법과 거부하면 못 쓰는 기능. 서버가 나라 밖에 있으므로 **처리 위탁과 함께 국외 이전**에 해당한다. 나라 · 보관 기간 · 학습에 쓰는지는 계약한 요금제의 약관에서 확인해 적는다(무료 요금제는 조건이 다를 수 있다). 별도 동의가 필요한지는 법률 검토로 정한다.

프로젝트 여럿([multi-project](../multi-project.md)): 공급자(용도별 포함) · 키 · 모델은 앱 전체 하나다. 프로젝트마다 달라야 하면 앱이 지금 프로젝트를 보고 고르는 `AiProvider` 빈을 낸다. `AiClient` 를 통째로 내면 `AiCallGate` · `AiUsageListener` 를 스스로 불러야 한다 — 안 부르면 하루 한도가 없는 것과 같다. 앱의 `AiProvider` 는 자기만의 `id` 를 쓰고 `skeleton.ai.provider` 에 적는다. `configured` · `model` 은 `get()` 으로 매번 계산하되 프로젝트 문맥이 없는 기동 때 불려도 던지지 않게 한다. 프로젝트별 키는 앱의 설정에 둔다(프로젝트 `config` 에 `ai-*.api-key` 를 적으면 기동 실패).

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:ai"))` |
| 함께 오는 모듈 | `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.ai` — [docs/config/modules/ai.yml](../config/modules/ai.yml) |
| 기본 동작 | 조건부. 어댑터 모듈이 있고 그 키가 있어야 보낸다. 어댑터가 둘이면 `provider` 로 고른다(안 고르면 꺼짐 + 기동 때 경고, 고른 쪽 키가 비면 다른 쪽으로 넘기지 않고 꺼짐). |
| 부팅에 필요한 것 | 없음 |
| 교체 지점 | `AiClient`, `AiProvider`, `AiCallGate`, `AiUsageListener` |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 |
| 테스트 | `modules/ai/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
