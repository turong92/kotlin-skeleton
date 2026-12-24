# ai-usage-jdbc

`ai` 로 보내는 호출을 세고 **하루 한도를 넘으면 보내지 않는다**(PostgreSQL · MySQL). 모듈을 넣고 숫자만 적으면 된다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:ai-usage-jdbc"))` |
| 함께 오는 모듈 | `ai`, `platform`, `persistence-jdbc` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.ai-usage` |
| 기본 동작 | 켜짐. 한도를 안 적으면 막지 않고 세기만 한다. |
| 부팅에 필요한 것 | `DataSource` 와 `db-*` 모듈 하나, 그리고 이 모듈의 마이그레이션이 적용된 스키마. DB 가 없으면 기동 실패(조용히 한도 없이 뜨지 않는다). |
| 교체 지점 | 없음 |
| 마이그레이션 | `modules/ai-usage-jdbc/src/main/resources/db/migration/postgresql`, `modules/ai-usage-jdbc/src/main/resources/db/migration/mysql` |
| 프론트 짝 | 없음 |
| 테스트 | `modules/ai-usage-jdbc/src/test`, `modules/ai-usage-jdbc/src/dbTest` (PostgreSQL · MySQL 컨테이너로 두 번 돈다 (`postgresTest`, `mysqlTest`)) |

## 한도

```yaml
skeleton:
  ai-usage:
    daily-calls: 1000        # 앱 전체. 비우면 한도 없음, 0 은 막음
    daily-tokens: 2000000    # 입력 + 출력
    purposes:
      - name: reply-draft    # AiRequest.purpose 와 글자까지 같아야 한다
        daily-calls: 200
```

- 한도를 다 쓰면 `AiClient` 가 `LIMITED` 를 돌려주고, 어느 한도인지 로그에 남는다. 앱 전체와 용도 한도 중 하나라도 차면 막고, 막은 호출은 세지 않는다.
- **호출 수 한도는 정확하다** — 보내기 전에 DB 에서 한 문장으로 확인하며 올리므로 서버가 여럿이어도 넘지 않는다. 보냈다가 실패한 호출도 센다. 공급자에 닿지도 못한 호출(DNS · 연결 거부)은 돈이 안 들었으므로 도로 뺀다.
- **토큰 한도는 넘칠 수 있다** — 이미 쓴 합이 한도에 닿았을 때부터 막는다. 그때 돌고 있던 호출만큼은 넘친다. 토큰을 모르는 호출(시간 초과 등)은 이 합에 안 잡히니 **호출 수 한도를 함께 적는다**.
- 용도 이름의 오타는 잡지 못한다(그 용도는 앱 전체 한도만 받는다). 앱 전체 한도를 늘 적어 둔다. 모양이 틀린 이름 · 같은 이름 두 번 · 음수 · 숫자가 하나도 없는 용도는 기동 실패. 적용된 한도는 기동 로그에 한 줄로 남는다 — 적었는데 `none` 이면 설정 이름이 틀린 것이다.
- 하루는 `zone` 의 자정에 바뀐다(비우면 `skeleton.time.default-zone` → `Asia/Seoul`). 자정을 넘겨 끝난 호출은 보낸 날의 것이다.
- **DB 가 고장 나면** 한도를 하나라도 적은 앱은 보내지 않는다(`INTERNAL`). 한도가 없는 앱은 보내고 경고만 남긴다. 다만 연결 풀이 연결을 기다리는 동안(기본 30초, 보내기 전과 뒤에 한 번씩) 늦어진다.
- **앱이 `AiClient` 를 직접 내면 한도가 걸리지 않는다**(기동 때 경고). 키나 모델을 바꾸려는 것이면 `AiProvider` 를 낸다.
- 프로젝트 여럿이면 프로젝트마다 따로 센다 — 셋이면 앱 전체로는 세 배까지 나간다([multi-project](../multi-project.md)).
- 앱이 `AiCallGate` 를 하나 더 내면 기동 실패다(문은 하나). 이 문을 감싸려면 앱의 것을 `@Primary` 로 내고, **앱의 검사를 먼저 하고 이 문을 마지막에 부른다** — 먼저 부르면 앱이 막은 호출도 한도를 먹는다.
- 사용자별 한도는 없다 — 그 API 에 [rate limit](platform.md) 을 건다.
- 설정 전체: [ai-usage-jdbc.yml](../config/modules/ai-usage-jdbc.yml)

## 사용량 읽기

`AiUsage.between(from, to)` 가 기간의 용도 · 회사 · 모델별 합(호출 수, 그중 토큰을 모르는 횟수, 입력 · 출력 토큰)을 돌려준다. 운영 화면은 없다. 토큰을 모르는 호출이 있으면 토큰 합은 «적어도 이만큼»이다 — 청구서와 다를 수 있다.

- 표 둘: `ai_usage_daily`(위의 사용량), `ai_usage_limits`(한도 계산용 하루 합). 날짜 · 용도 · 회사 · 모델 · 횟수 · 토큰뿐이고 프롬프트 · 답 · 사용자 id 는 없다.
- 하루에 용도 × 회사 × 모델만큼만 쌓여(보통 수십 줄) 오래된 줄을 지우는 작업을 두지 않는다. 그래서 용도에 사용자 id 처럼 끝없이 느는 값을 넣지 않는다.
- 부르는 쪽 트랜잭션이 되돌려져도 센 값은 남는다. AI 는 트랜잭션 밖에서 부른다 — 안에서 부르면 연결을 둘 쥐고, 풀 크기만큼 동시에 부르면 서로 연결을 기다리다 모두 실패한다.
- 호출 중에 서버가 죽으면 한도에는 세어지고 `ai_usage_daily` 에는 빠진다.

자세히: [ai](ai.md) · [스키마 관리](../schema-management.md)

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
