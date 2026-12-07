# admin-service-caller

통합 어드민 서버가 앱의 운영 경로를 **서비스 자격(공유 토큰)** 으로 대신 부르는 길. 사람의 로그인(JWT) 없이 헤더 두 개로 들어오고, 요청은 설정된 서비스 계정으로 인증된 것으로 다뤄진다. 모듈 기본은 꺼짐 — 토큰 또는 계정 id 가 비면 헤더는 없는 것으로 친다.

**헤더** `X-Admin-Service-Token`(공유 토큰, 상수 시간 비교 — 길이가 달라도 같은 길이의 해시끼리 비교) · `X-Admin-Operator`(감사용 운영자 표시, 필수 — 비면 401). 토큰이 틀리면 401. 토큰 원문은 로그 · 설정 `toString` 어디에도 없고 운영자 표시만 로그에 남는다(제어 문자는 `_` 로, 200자까지).

**통하는 곳** 설정 `paths`(PathPattern, 기본 `/api/v1/admin` 아래 전부) 안의 요청만. 다른 경로의 헤더는 보지 않는다(그 경로의 평소 인증 규칙 그대로).

**주체** `AdminServiceAuthentication` — `name` 은 설정된 `account-id`, 역할 없음, `NonInteractiveAuthentication`(`auth`) 표지. 「사람에게만 거는 문」(약관 재동의 · 2단계 인증 등)은 이 표지 또는 클래스를 읽어 서비스 자격을 건너뛰게 앱이 끼운다 — 서비스 자격은 사람이 아니라 동의할 수 없다. 앱 전용 문은 모듈이 모르고, 앱이 해당 빈을 바꿔 끼운다.

**권한** 서비스 자격에 대한 `OperatorAccess` 판정은 설정 `permissions` 로 못 박는다(저장된 역할을 보지 않고, 전권 `*` 도 아니다 — 설정에 `*` 이 오면 기동이 거절된다. 비면 아무 권한 없음). 다른 계정을 묻는 판정은 앱의 원래 판정 그대로. `OperatorAccess` 빈은 `BeanPostProcessor` 로 감싼다.

**끼우는 법** 필터는 `HttpSecurity` 에 `BeanPostProcessor` 로 더해진다(`UsernamePasswordAuthenticationFilter` 앞 — JWT 필터보다 먼저 인증하면 JWT 필터는 건너뛴다). `auth` 의 기본 보안 체인도, 앱이 직접 만든 체인도 `HttpSecurity` 로 만들었다면 그대로 붙는다. 필터는 빈이 아니다(빈이면 서블릿 필터로 한 번 더 등록된다).

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:admin-service-caller"))` |
| 함께 오는 모듈 | `auth`, `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.admin-service` — [docs/config/modules/admin-service-caller.yml](../config/modules/admin-service-caller.yml) |
| 기본 동작 | 꺼짐(토큰 · 계정 id 가 비면). 켜면 `paths` 기본 `/api/v1/admin` 아래 전부, 권한 없음 |
| 부팅에 필요한 것 | `AuthErrorWriter`(`auth`) · 보안 체인(`HttpSecurity`) |
| 교체 지점 | 없음 — 앱의 운영자 판정 빈이 이 모듈에 감싸일 뿐이다. 앱 전용 문(재동의 등)은 앱이 서비스 자격 표지를 읽어 건너뛰게 끼운다 |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 |
| 테스트 | `modules/admin-service-caller/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
