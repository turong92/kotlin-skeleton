---
name: cold-start
description: scale-to-zero(Cloud Run 등)로 올리는 앱의 기동·첫 요청을 줄이거나, 새 모듈·외부 SDK 빈을 넣을 때 쓴다. 상시 인스턴스·주기 깨우기 없이 콜드스타트를 줄이는 규칙.
---

# 콜드스타트 줄이기

0으로 줄어드는 서비스는 첫 요청이 기동을 기다린다. **기동을 짧게** 만들고, 남는 시간은 화면이 가리게 한다(react-skeleton 의 `fast-first-paint` 스킬).

## 규칙

1. **상시 인스턴스(min 1)·주기 깨우기(스케줄러 핑)로 숨기지 않는다.** 돈이 계속 나가고 원인이 가려진다.
2. **시작 확인은 TCP.** `deploy/app.yaml` 의 `cloudrun.startup_probe` 기본이 `tcp` 다. HTTP 로 바꾸면 /health 가 뜰 때까지(DB·Redis 연결 포함) 트래픽을 못 받는다. 바꿀 이유가 있을 때만 `http`.
3. **무거운 연결 부품은 처음 쓸 때 만들거나 뒤에서 만든다.** 외부 SDK 클라이언트(S3·클라우드 SDK·HTTP 클라이언트 풀)는 기동 경로에서 빼고 `@Lazy`, `ObjectProvider`, 또는 기동 뒤 배경 초기화로. 서로 기다릴 이유가 없는 초기화는 병렬로.
   - **설정 검증은 기동 때 그대로 한다**(fail-fast). 빠지는 건 연결·핸드셰이크·클라이언트 생성뿐이다.
4. **운영에서 안 쓰는 부품은 운영에 싣지 않는다.** 문서 UI·개발 도구 스타터는 local 프로필이나 `developmentOnly` 로. 아무도 안 보는 지표·액추에이터 끝점은 끈다.
5. **JVM 이면 CRaC 체크포인트를 쓴다.** `-Pcrac` 이미지는 굽는 동안 예열한다(`docs/native-image.md`, `deploy/cloudrun/README.md`). 첫 요청에 쓰는 경로를 예열 목록에 넣는다.

## 어디가 느린지 먼저 잰다

- 빈 생성 시간: `ApplicationStartup`(`BufferingApplicationStartup`) 이나 `/actuator/startup` 으로 자기 시간이 긴 빈 상위 몇 개를 본다. 짐작으로 고치지 않는다.
- 두 군데서 잰다. ① 로컬 docker `--cpus=1`(Cloud Run 1 vCPU 와 비슷한 조건) ② 실제 콜드: 15분 넘게 요청이 없던 뒤 첫 요청. Cloud Run 로그의 기동 시간과 첫 요청 응답 시간을 같이 적는다.
- 같은 이미지라도 Cloud Run 숫자가 로컬보다 몇 배 크게 흔들린다. 한 번 재서 결론 내지 말고 서너 번.

## 보고

전후 숫자(기동 시간·첫 요청 시간·느린 빈 상위)와 잰 조건(로컬/실제 콜드, CPU)을 같이 적는다. 고치지 않은 이유가 있는 빈은 이유를 한 줄.
