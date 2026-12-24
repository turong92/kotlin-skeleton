# notification-mail

SMTP 로 메일을 보내는 `MailSender` 를 준다 (`spring.mail.*` 위에).
`enabled=true` · `spring.mail.host` · 발신자(`from`)를 정하기 전에는 꺼져 있다.

**같은 메일 다시 보내기**: `MailMessage.idempotencyKey` 를 주면 같은 키의 메일은 같은 `Message-ID` 로 나간다(키는 해시한다). 두 번 보내는 것을 막지는 않는다 — 받는 쪽 메일 서버가 접을 수 있게 할 뿐이다. 직접 만든 `MailSender` 는 메일 서비스의 멱등 키로 넘기면 된다.
**로그**: 발송 실패 로그에는 받는 사람 수 · 제목 · 이메일 주소를 가린 오류 문장만 남는다.

**광고 종류의 메일**(선택 연동 — `notification` 모듈이 같이 있을 때, 연동 코드는 notification 모듈 쪽 `AdvertisingMailSender` 에 있다): `skeleton.notification.advertising.types` 를 정하면 앱에 있는 모든 `MailSender` 빈(바꿔 낀 것도)이 감싸져, `MailMessage.notificationType` 이 광고 종류인 메일은 푸시와 같은 게이트를 지난다 — 동의가 없으면 보내지 않고(`accepted=false`), 야간에도 광고 동의만 있으면 보낸다(전자우편은 야간 규칙 밖 - 정보통신망법 시행령 제61조 제2항). 보내는 것은 제목에 `(광고)` · 본문(text · html) 끝에 전송자 명칭(`sender-name`) · `body-suffix`(수신 거부 방법)가 붙는다(전송자 연락처는 앱이 본문에 싣는다). 동의는 계정마다 보므로 광고 메일은 `accountId` 가 필수이고 받는 사람은 한 명이어야 한다(아니면 거절). `notificationType` 이 없는 메일은 정보성이라 그대로 나간다 — 광고인지 표시하는 것은 보내는 코드의 몫이다. 광고 메일은 `notificationType` · `accountId` 가 필수이고, `JavaMailSender` 를 직접 쓰면 이 게이트를 지나지 않는다 - `MailSender` 로 보낸다. 감싼 빈은 `MailSender` 로만 주입된다(`SmtpMailSender` 같은 구체 타입으로는 못 받는다). 광고 종류가 없으면 아무것도 바뀌지 않는다. 규칙은 notification-legal 모듈 문서에 있다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:notification-mail"))` |
| 함께 오는 모듈 | `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.notification-mail` — [docs/config/modules/notification-mail.yml](../config/modules/notification-mail.yml) |
| 기본 동작 | 꺼짐. `enabled=true` + `spring.mail.host` + `from` 으로 켠다. |
| 부팅에 필요한 것 | 없음. 켤 때 SMTP 서버가 필요하다. |
| 교체 지점 | `MailSender` |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 |
| 테스트 | `modules/notification-mail/src/test` |

프로젝트 여럿([multi-project](../multi-project.md)): 발신자 `from` 은 프로젝트마다(`skeleton.projects.<id>.config.notification-mail.from`) **필수**이고 공통 값으로 내려가지 않는다(다른 서비스 이름의 주소로 나가면 안 된다) — 없으면 기동 실패. 브랜드(메일 본문의 서비스 이름 · 링크 주소)는 계정 메일이면 `account.mail.*`, 직접 만드는 메일이면 앱이 정한다. SMTP 접속(`spring.mail.*`)은 서버 공통이다 — 프로젝트별 SMTP 는 범위 밖.

자세히: [메일 상세](../notification-mail.md)

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
