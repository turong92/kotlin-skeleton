# admin-access-cloudflare

**Cloudflare Access 가 앞에 선 운영 경로의 문.** 운영자는 Access 에서 로그인하고(메일 코드 · SSO), 앱은 Access 가 붙여 보내는 `Cf-Access-Jwt-Assertion` 을 직접 검증해서 허용 메일 목록의 사람을 운영자로 인증한다. 앱 계정 · 비밀번호가 필요 없다. 모듈 기본은 꺼짐 — `team-domain` 과 `aud` 를 모두 주면 켜지고, 하나만 주면 기동이 실패한다.

**검증** RS256 서명(`https://<team-domain>/cdn-cgi/access/certs` 의 공개키, 캐시 · 키 회전 시 다시 받는다) · 발급자 `https://<team-domain>` · AUD · 만료(`exp` 필수). 하나라도 틀리면 401. 토큰은 맞는데 메일이 `allowed-emails` 에 없으면 403(대소문자 · 앞뒤 공백 무시, 목록이 비면 아무도 못 들어온다). 토큰 원문과 메일은 로그에 남기지 않는다.

**통하는 곳** 설정 `paths`(PathPattern, 기본 `/api/v1/admin` 아래 전부) 안에서 헤더가 있는 요청만. 헤더가 없으면 앱의 평소 인증 규칙 그대로다 — 이 모듈은 문을 하나 더할 뿐, 기존 JWT 운영자 길을 막지 않는다.

**주체 · 권한** `AdminAccessAuthentication` — `name` 은 소문자 메일, 역할 없음, `NonInteractiveAuthentication`(`auth`) 표지. 이 운영자에 대한 `OperatorAccess` 판정은 전권(`*`), 다른 계정을 묻는 판정은 앱의 원래 판정 그대로. 감사 기록의 행위자는 메일이 된다(개인정보 보관 정책에 넣는다). `name` 을 앱 계정 id 로 읽는 코드는 이 주체에게 계정이 없다고 다뤄야 한다.

**CSRF** Access 는 브라우저 쿠키로 로그인을 유지하고 헤더는 Cloudflare 가 붙인다. 그래서 다른 페이지가 보낸 쓰기에도 헤더가 붙는다. 쿠키 `SameSite` 로는 형제 서브도메인(같은 사이트)의 요청을 못 막으므로, 필터가 **읽기(GET · HEAD · OPTIONS)가 아닌 요청**은 자기 출처에서 온 것만 받는다: `Sec-Fetch-Site` 가 `same-origin` · `none` 이거나, 그 헤더가 없으면 `Origin` 이 `Host` 와 같아야 한다(둘 다 없으면 브라우저가 아니라 통과). 아니면 403. 화면이 API 와 다른 출처면 `skeleton.admin-access.allowed-origins` 에 적는다. JWKS 받기는 연결 · 읽기 5초 상한.

**배포** Cloud Run 이면 `deploy/cloudrun` 의 옵트인 블록이 Access 애플리케이션 · 허용 정책 · 비밀 판을 만든다(`deploy/cloudrun/README.md` 「Cloudflare Access」).

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:admin-access-cloudflare"))` |
| 함께 오는 모듈 | `auth`, `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.admin-access` — [docs/config/modules/admin-access-cloudflare.yml](../config/modules/admin-access-cloudflare.yml) |
| 기본 동작 | 꺼짐(`team-domain` · `aud` 가 비면). 켜면 `paths` 기본 `/api/v1/admin` 아래 전부, 허용 메일 없음 |
| 부팅에 필요한 것 | `AuthErrorWriter`(`auth`) · 보안 체인(`HttpSecurity`). 켜면 `<team-domain>` 으로 나가는 HTTPS |
| 교체 지점 | `AccessTokenVerifier`(빈을 정의하면 대체) |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 |
| 테스트 | `modules/admin-access-cloudflare/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
