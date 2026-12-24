#!/usr/bin/env bash
# scripts/new-project.sh 의 테스트.
#
#   scripts/test-new-project.sh            # 빠른 검사 (기본, 수 초~수십 초): 인자 검증 · 모듈 닫힘 · 파일 가지치기 · rename 잔여 검사
#   scripts/test-new-project.sh --quick    # 위와 같다 (./gradlew check 가 부른다)
#   scripts/test-new-project.sh --full     # 위 + 열한 조합을 임시 디렉토리에 찍어 각각 ./gradlew build (Docker/Testcontainers 필요, 순차, 수 분)
#
# --full 은 하루 한 번 CI 의 nightly 워크플로(.github/workflows/nightly.yml)가 돈다 (push · PR 의 new-project.yml 은 --quick 만). 조합:
#   1. 기본값만
#   2. --modules job-queue-jdbc,notification-mail,storage-s3,scheduler
#   3. --db mysql --modules job-queue-jdbc,alert-jdbc   (주인 경보 + 그 DB 기록을 MySQL 로 — compileOnly 연동 모듈이 닫힘에 따라온다)
#   4. --modules persistence-jooq,job-queue-jdbc,notification-jdbc   (jOOQ 코드 생성이 형제 모듈 마이그레이션을 파싱한다)
#   5. --with-sample   (제품 모양 예시 앱 apps/sample 이 남고, 그 앱의 모듈이 닫힘에 더해진다)
#   6. --modules board,board-jdbc   (게시판: board 의 compileOnly 의존 notification · idempotency 가 소스로 따라오고, board-jdbc 의 dbTest 가 두 DB 로 돈다)
#   7. --modules redis-core,redis-lock   (Redis 환경변수 테스트가 프로젝트 접두사로 찍혀 돈다 — 배포 계약의 <ENV_PREFIX>_REDIS_*)
#      (1 · 3 · 5 · 6 은 스타터의 약관 · 동의(legal-jdbc)를 함께 빌드한다 — 3 은 MySQL 트리거 마이그레이션, 5 는 앱 소유 문서 · 재동의 여정 시험)
#   9. --modules payment,payment-jdbc,payment-toss   (결제 장부: payment 의 testFixtures[저장소 계약 시험 · 가짜 결제사]가 찍히고 payment-jdbc 의 dbTest 가 두 DB 로 돈다 — `8-payment`)
#  10. --modules authz,authz-jdbc   (운영자 역할 관리: 스타터의 account-jdbc 와 함께 — RoleHolders 가 붙는 조립, authz-jdbc 의 dbTest 가 두 DB 로 돈다 — `10-authz`. 「authz 를 뺀」 조합은 `1-defaults`)
#  11. --modules dashboard,dashboard-jdbc,dashboard-cloudflare,dashboard-ga   (관리자 대시보드: 스타터의 account-jdbc · auth-session-jdbc 가 가입 · 활성 카드를 기여하고 dashboard-jdbc 의 dbTest 가 두 DB 로 돈다 — `11-dashboard`. 「dashboard 를 뺀」 조합은 `1-defaults`)
#  12. --modules coupon,coupon-jdbc   (쿠폰만 - 정의 · 쿠폰함 · 공용 코드 · 지급기 · 할인 수단, coupon-jdbc 의 dbTest 가 두 DB 로 돈다 - `12-coupon`)
#  13. --modules point,point-jdbc   (포인트만 - 적립 · 차감 · 소멸 · 지급기, point-jdbc 의 dbTest 가 두 DB 로 돈다 - `13-point`)
#  14. --modules campaign,campaign-jdbc,reward,reward-jdbc   (이벤트 + 지급 일꾼만 - 지급기(쿠폰 · 포인트) 없이 건이 FAILED 로 남고 기동은 된다 - `14-campaign`)
#  15. --modules payment,payment-jdbc,payment-toss,catalog,catalog-jdbc   (상품 · 가격 카탈로그: 결제 계약 구현이 결제 장부와 함께 선다, catalog-jdbc 의 dbTest 가 두 DB 로 돈다 - `15-catalog`)
#   8. docs/new-project-recipe.md 의 작업 예 3개(<!-- kotlin-stamp: … --> 블록의 명령 그대로) — 커뮤니티 · 유료 SaaS(--db mysql) · 콘텐츠 SSR(스타터 그대로)
# macOS bash 3.2 와 GNU bash 에서 돈다. 임시 디렉토리는 끝나면 지운다 (KEEP=1 이면 남긴다).
set -euo pipefail

MODE="${1:---quick}"
case "$MODE" in --quick|--full) ;; *) echo "usage: $0 [--quick|--full]" >&2; exit 2 ;; esac

SRC="$(cd "$(dirname "$0")/.." && pwd)"
SCRIPT="$SRC/scripts/new-project.sh"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/new-project-test.XXXXXX")"
trap '[ "${KEEP:-0}" = 1 ] || rm -rf "$TMP"' EXIT

FAILURES=0
pass() { echo "  ✓ $1"; }
fail() { echo "  ✗ $1"; FAILURES=$((FAILURES + 1)); }
# 계약 스크립트의 두 함수만 떼어 불러 본다(스크립트 본문 · docker 는 실행하지 않는다) — 자기 자신을 부르는 재귀면 끝나지 않거나 비밀 줄이 없다
deploy_env_shape() {
  local fns line name body; fns="$(grep -E '^(secret_env|contract_env)\(\)' "$1")" || return 1
  # 어느 함수든 자기 이름을 본문에 담으면(재귀) 실패 — 실행하기 전에 읽어서 가른다
  while IFS= read -r line; do
    name="${line%%()*}"; body="${line#*()}"
    case "$body" in *"$name"*) return 1 ;; esac
  done <<<"$fns"
  # 그래도 실행은 30초 알람 안에서만(5초는 빌드가 맥을 꽉 채울 때 걸렸다) 한다 (스크립트 본문 · docker 는 실행하지 않는다)
  run() { perl -e 'alarm 30; exec @ARGV' bash -c "$fns; $1"; }
  # 비밀은 `-e NAME=값` 한 쌍(두 줄)씩 - 첨부 키 · 비회원 업로드 · 공개 영역 비밀 …이 늘어도 쌍이어야 하고, contract_env 는 DB 세 쌍 + 그 비밀들이다
  local secrets; secrets="$(DBNAME=x run 'secret_env | wc -l | tr -d " "')"
  [ "${secrets:-0}" -ge 2 ] && [ $((secrets % 2)) = 0 ] || return 1
  [ "$(DBNAME=x run contract_env | grep -c '^-e$')" = $((3 + secrets / 2)) ] || return 1
  grep -q '^[A-Z0-9_]*_STORAGE_WEB_KEY_SECRET=.\{32,\}' <<<"$(DBNAME=x run contract_env)"
}
check() { # check "<설명>" <명령...>  — 명령이 성공하면 통과
  local what="$1"; shift
  # 명령이 없으면 통과가 아니라 실패다 — 빈 "$@" 는 성공으로 읽혀 단정이 말없이 사라진다 (명령이 다른 호출의 뒤 인자로 붙어 버린 실수가 있었다)
  if [ "$#" = 0 ]; then fail "$what — check 에 명령이 없다 (시험 스크립트의 실수)"; return; fi
  if "$@" >/dev/null 2>&1; then pass "$what"; else fail "$what"; fi
}
has_line() { grep -Eq -- "$1" "$2"; }
lacks_line() { ! grep -Eq -- "$1" "$2"; }
includes() { { grep -o 'include(":[a-z0-9:-]*")' "$1" || true; } | sed -E 's/include\("(.*)"\)/\1/' | sort | tr '\n' ' ' | sed 's/ $//'; }

# 찍은 프로젝트의 문서(docs/modules/*.md · 결제가 건드리는 docs/deploy.md · errors.md · payment-http-contract.md)의 상대 링크가 모두 풀리는가 — ModuleDocumentationTest 의 "relative links on pages resolve" 와 같은 규칙이다.
# 고르지 않은 모듈의 문서는 지워지므로, 선택 형제 모듈 문서로 링크하면 그 조합의 ./gradlew build 가 깨진다(링크 대신 백틱 이름으로 적는다).
doc_links_broken() { # doc_links_broken <프로젝트>  — 깨진 링크를 "<문서>: <링크>" 한 줄씩 (없으면 출력 없음)
  local dir="$1" page link
  for page in "$dir"/docs/modules/*.md "$dir"/docs/deploy.md "$dir"/docs/errors.md "$dir"/docs/payment-http-contract.md; do
    [ -f "$page" ] || continue
    while IFS= read -r link; do
      [ -e "$(dirname "$page")/$link" ] || echo "${page#$dir/}: $link"
    done < <(grep -oE '\]\([^)#[:space:]]+' "$page" | sed -E 's/^\]\(//' | grep -Ev '^(https?://|mailto:)' || true)
  done
}
check_docs_links() { # check_docs_links "<설명>" <프로젝트>
  local broken; broken="$(doc_links_broken "$2")"
  if [ -z "$broken" ]; then pass "$1"; else fail "$1 — 깨진 링크: $(echo "$broken" | head -3 | tr '\n' ';')"; fi
}

expect_exit() { # expect_exit <기대 종료코드> "<설명>" <명령...>
  local want="$1" what="$2"; shift 2
  local out got=0
  out="$("$@" 2>&1)" || got=$?
  if [ "$got" = "$want" ]; then pass "$what (exit $got)"; else fail "$what — exit $got, expected $want: $(echo "$out" | head -3)"; fi
  LAST_OUTPUT="$out"
}

stamp() { # stamp <dir> <옵션...>  — 항상 같은 이름으로 찍는다
  local dir="$1"; shift
  bash "$SCRIPT" "$dir" com.acme.shop acme Acme "$@"
}

echo "== 1. 인자 검증"
# set -o pipefail 에서 `값 | grep -q` 는 grep 이 먼저 끝나면 앞쪽이 SIGPIPE 로 죽어 가끔 거짓 실패한다(unknown module 오판이 실제로 났다) — here-string 을 쓴다
check "스크립트에 값을 파이프로 grep -q 에 넘기는 곳이 없다 (here-string 을 쓴다)" bash -c "! grep -nE '(echo|printf)[^|]*[|] *grep -[a-zA-Z]*q' '$SRC/scripts/new-project.sh' '$SRC/scripts/test-new-project.sh' '$SRC/scripts/test-deploy-contract.sh'"
check "찍는 스크립트들의 첫 줄이 셔뱅이다 (직접 실행 · /bin/sh 대체 실행 방지)" bash -c "for f in '$SRC/scripts/new-project.sh' '$SRC/scripts/test-new-project.sh'; do head -1 \"\$f\" | grep -q '^#!' || exit 1; done"
expect_exit 2 "인자 없이 부르면 사용법과 함께 exit 2" bash "$SCRIPT"
expect_exit 2 "없는 모듈은 exit 2" bash "$SCRIPT" "$TMP/x1" com.acme.shop acme Acme --modules no-such-module
grep -q "job-queue-jdbc" <<<"$LAST_OUTPUT" && pass "없는 모듈 오류가 유효한 모듈 목록을 보여 준다" || fail "유효한 모듈 목록이 없다: $LAST_OUTPUT"
[ ! -e "$TMP/x1" ] && pass "검증 실패는 아무것도 만들지 않는다" || fail "검증 실패인데 $TMP/x1 이 생겼다"
mkdir "$TMP/exists"
expect_exit 2 "대상 디렉토리가 이미 있으면 exit 2" bash "$SCRIPT" "$TMP/exists" com.acme.shop acme Acme
expect_exit 2 "--db 는 postgresql | mysql" bash "$SCRIPT" "$TMP/x2" com.acme.shop acme Acme --db oracle
expect_exit 2 "알 수 없는 옵션은 exit 2" bash "$SCRIPT" "$TMP/x3" com.acme.shop acme Acme --nope
expect_exit 2 "--modules 에 방언 모듈을 넣으면 --db 를 쓰라며 exit 2" bash "$SCRIPT" "$TMP/x4" com.acme.shop acme Acme --modules db-mysql
expect_exit 2 "--with-workbench 는 PostgreSQL 전용이라 --db mysql 과 같이 못 쓴다" bash "$SCRIPT" "$TMP/x5" com.acme.shop acme Acme --with-workbench --db mysql
expect_exit 2 "--with-sample 은 PostgreSQL 전용이라 --db mysql 과 같이 못 쓴다" bash "$SCRIPT" "$TMP/x6" com.acme.shop acme Acme --with-sample --db mysql
expect_exit 2 "대상이 소스 레포 안이면 exit 2" bash "$SCRIPT" "$SRC/stamped-inside" com.acme.shop acme Acme
[ ! -e "$SRC/stamped-inside" ] && pass "레포 안에는 아무것도 만들지 않는다" || { fail "레포 안에 만들었다"; rm -rf "$SRC/stamped-inside"; }
# 레포 안에서 `../내-프로젝트` 로 부르는 것이 가장 흔한 첫 시도다 — 경로를 정리하지 않으면 "레포 안" 으로 오인된다
REL="$(python3 -c 'import os,sys; print(os.path.relpath(sys.argv[1], sys.argv[2]))' "$TMP/relative-target" "$SRC")"
expect_exit 0 "레포 안에서 ../ 로 레포 밖(\$REL)을 가리키면 찍힌다" bash -c "cd '$SRC' && bash scripts/new-project.sh '$REL' com.acme.shop acme Acme"
check "상대 경로 대상이 실제 레포 밖에 만들어졌다" test -f "$TMP/relative-target/settings.gradle.kts"

echo "== 2. 기본값만"
MARKER="$TMP/marker"; touch "$MARKER"; sleep 1
A="$TMP/a"
expect_exit 0 "기본 조합을 찍는다 (rename 잔여 검사 포함)" stamp "$A"
check "찍은 프로젝트의 마이그레이션 잠금이 맞다 (migrations-lock.pl --check) — 기본 조합" bash -c "cd '$A' && perl scripts/migrations-lock.pl --check"
check "찍은 프로젝트의 위험한 마이그레이션 검사(migration-risk.pl)는 찍은 직후 통과하고, 앱이 더한 새 컬럼 삭제는 잡는다" bash -c "cd '$A' && perl scripts/migration-risk.pl >/dev/null && f=apps/api/src/main/resources/db/migration/postgresql/V29991231000000__risk_probe.sql && echo 'alter table x drop column y;' > \$f && { perl scripts/migration-risk.pl >/dev/null 2>&1; rc=\$?; rm -f \$f; test \$rc -eq 1; }"
check "스타터 앱만 남는다 (apps/workbench 없음)" test -d "$A/apps/api" -a ! -e "$A/apps/workbench"
check "build · .gradle · .git · .superpowers 는 복사하지 않는다" bash -c "! ls -d '$A/build' '$A/.gradle' '$A/.git' '$A/.superpowers' '$A/.kotlin' 2>/dev/null | grep -q ."
check ".claude 는 레포 스킬(.claude/skills)만 가져간다 — 작업 폴더 · 개인 설정은 없다" bash -c "test -d '$A/.claude/skills' && test \"\$(ls -A '$A/.claude')\" = skills"
# 스타터에는 계정(account-jdbc · auth-session-jdbc)이 들어 있다 — 그 모듈들의 compileOnly 선택 통합(alert · auth-social · captcha-turnstile · idempotency · job-queue-jdbc · notification-mail)은
# 소스가 따라오지만(컴파일에 필요) 앱의 런타임 클래스패스에는 없다
want=":apps:api :modules:account :modules:account-jdbc :modules:account-password :modules:alert :modules:auth :modules:auth-password :modules:auth-session :modules:auth-session-jdbc :modules:auth-social :modules:captcha-turnstile :modules:db-postgresql :modules:idempotency :modules:job-queue-jdbc :modules:legal :modules:legal-jdbc :modules:migration :modules:migration-flyway :modules:notification-mail :modules:persistence-jdbc :modules:platform :modules:time"
got="$(includes "$A/settings.gradle.kts")"
[ "$got" = "$want" ] && pass "settings.gradle.kts 는 스타터 모듈과 그 닫힘만 포함한다" || fail "settings includes: [$got] expected [$want]"
check "샘플 앱은 기본으로 빠진다 (apps/sample · 그 문서 · 그 실행 스크립트)" bash -c "test ! -e '$A/apps/sample' && test ! -e '$A/docs/sample.md' && test ! -e '$A/scripts/dev-sample.sh' && test ! -e '$A/scripts/sample-e2e-backend.sh'"
check "안내 문서(AGENTS.md · apps/AGENTS.md · README.md)에 샘플 구역과 표식이 남지 않는다" bash -c "! grep -q 'apps/sample\|sample:start\|sample:end' '$A/AGENTS.md' '$A/apps/AGENTS.md' '$A/README.md'"
check "찍힌 AGENTS.md 에 스켈레톤 레포 전용 구역(skeleton-only 표식 · \"이 레포는 뼈대다\")이 남지 않는다" bash -c "! grep -q 'skeleton-only\|이 레포는 뼈대다' '$A/AGENTS.md' '$A/apps/AGENTS.md' '$A/README.md'"
check "찍힌 프로젝트의 CLAUDE.md 는 @AGENTS.md 껍데기다 (루트 · apps · modules)" bash -c "for d in . apps modules; do test \"\$(cat '$A'/\$d/CLAUDE.md)\" = '@AGENTS.md' && test -f '$A'/\$d/AGENTS.md || exit 1; done"
check "샘플 앱만 쓰는 모듈은 기본 조합에 없다 (notification-sse · storage-s3 · board)" bash -c "! grep -q 'notification-sse\|storage-s3\|board' '$A/settings.gradle.kts'"
check "선택되지 않은 모듈 디렉토리가 없다 (redis-core)" test ! -e "$A/modules/redis-core"
check "선택되지 않은 모듈의 설정 블록도 없다" test ! -e "$A/docs/config/modules/redis-core.yml"
check "선택된 모듈의 설정 블록은 남는다 (time)" test -f "$A/docs/config/modules/time.yml"
check "모듈 테이블 이름에 접두사가 없다 — 찍은 프로젝트에도 skeleton_ · acme_ 테이블이 없다 (docs/table-names.md)" bash -c "grep -rhiE 'create table( if not exists)? +(skeleton|acme)_' '$A/modules' --include=*.sql | grep -q . && exit 1; grep -rhiqE 'create table( if not exists)? +accounts' '$A/modules/account-jdbc/src/main/resources/db/migration/postgresql'"
check "찍은 프로젝트의 SQL · Kotlin 에 skeleton_ 식별자가 남지 않는다 (리프레시 쿠키 이름은 acme_refresh)" bash -c "! grep -rIlE 'skeleton_[a-z]' '$A' --include=*.sql --include=*.kt --include=*.kts | grep -q . && grep -rq 'acme_refresh' '$A/modules/auth-session/src/main'"
RL="$TMP/rl"; mkdir -p "$RL/modules/x/src/main/resources" && printf 'create table skeleton_leftover (id int);\n' > "$RL/modules/x/src/main/resources/V1__x.sql" && cp "$SRC/settings.gradle.kts" "$RL/settings.gradle.kts"
expect_exit 1 "rename 잔여 검사는 남은 skeleton_ 테이블 이름을 잡아 실패한다" bash "$SRC/scripts/rename-skeleton.sh" com.acme.shop acme Acme "$RL"
check "선택되지 않은 모듈의 문서 쪽(docs/modules)도 없다 (redis-core)" test ! -e "$A/docs/modules/redis-core.md"
check "선택된 모듈의 문서 쪽은 남는다 (time)" test -f "$A/docs/modules/time.md"
check "모듈 색인에서 지운 모듈의 행이 빠지고 남은 모듈의 행은 남는다" bash -c "! grep -q '](redis-core.md)' '$A/docs/modules/README.md' && ! grep -q '](async.md)' '$A/docs/modules/README.md' && grep -q '](time.md)' '$A/docs/modules/README.md' && grep -q '](auth.md)' '$A/docs/modules/README.md'"
check "dbTestModules 에는 스타터의 DB 모듈(계정 · 세션)과 compileOnly 로 따라온 job-queue-jdbc 가 든다" has_line 'val dbTestModules = setOf\(":modules:account-jdbc", ":modules:auth-session-jdbc", ":modules:job-queue-jdbc", ":modules:legal-jdbc"\)' "$A/build.gradle.kts"
check "기본값으로 찍어도 약관 · 동의(legal-jdbc)가 스타터에 한 줄로 들어 있고 문서 · 계약이 남는다" bash -c "grep -q 'modules:legal-jdbc' '$A/apps/api/build.gradle.kts' && test -f '$A/docs/legal.md' && test -f '$A/docs/legal-http-contract.md' && test -f '$A/docs/modules/legal.md' && test -f '$A/modules/legal-jdbc/src/main/resources/db/migration/postgresql'/*legal.sql"
check "찍은 스타터의 약관 시험은 새 패키지 · 접두사로 찍힌다 (skeleton 이름 · skeleton.legal 흔적 없음)" bash -c "! grep -rq 'dev.sumin.skeleton\\|skeleton\\.legal' '$A/modules/legal/src/main' '$A/apps/api/src' && grep -q 'acme.legal' '$A/modules/legal/src/main/kotlin/com/acme/shop/legal/LegalProperties.kt'"
check "legal 의 TEMPLATE 문서(모듈 리소스)가 남고, 시험 배포 안내(ACKNOWLEDGE_TEMPLATE)가 배포 선언에 찍힌 접두사로 있다" bash -c "test -f '$A/modules/legal/src/main/resources/legal-templates/manifest.json' && grep -q 'ACME_LEGAL_ACKNOWLEDGE_TEMPLATE' '$A/deploy/app.yaml'"
check "찍은 legal 의 TEMPLATE 위치(Kotlin 상수)가 실제 리소스 디렉터리를 가리킨다 (rename 이 skeleton-<소문자> 를 바꿔도 깨지지 않는다)" bash -c "loc=\$(sed -n 's/.*TEMPLATE_LOCATION = \"classpath:\\(.*\\)\".*/\\1/p' '$A/modules/legal/src/main/kotlin/com/acme/shop/legal/LegalAutoConfiguration.kt'); test -n \"\$loc\" && test -f \"$A/modules/legal/src/main/resources/\${loc}manifest.json\""
check "새 프로젝트에는 new-project 도구가 따라오지 않는다" bash -c "! ls '$A/scripts/new-project.sh' '$A/scripts/test-new-project.sh' '$A/.github/workflows/new-project.yml' 2>/dev/null | grep -q ."
check "새 프로젝트에는 스켈레톤의 nightly.yml 이 없고 ci.yml 은 -x 없이 전체 build 를 돈다 (없는 태스크의 -x 는 실패한다)" bash -c "test ! -e '$A/.github/workflows/nightly.yml' && grep -q -- '- run: ./gradlew build\$' '$A/.github/workflows/ci.yml' && ! grep -q -- ' -x ' '$A/.github/workflows/ci.yml'"
check "rootProject.name 이 바뀐다" has_line 'rootProject.name = "acme"' "$A/settings.gradle.kts"
check "패키지가 바뀐다" test -f "$A/apps/api/src/main/kotlin/com/acme/shop/app/api/ApiApplication.kt"
check "starter 테스트의 부재 단언은 그대로 (모듈을 더하지 않았다)" has_line 'software.amazon.awssdk.services.s3.S3Client' "$A/apps/api/src/test/kotlin/com/acme/shop/app/api/StarterCompositionIntegrationTest.kt"
check "application.yml 에 모듈 블록 구역이 없다 (--modules 를 안 줬다)" lacks_line 'new-project: module config blocks' "$A/apps/api/src/main/resources/application.yml"
check "로컬 한 줄 실행 스크립트가 따라온다 (scripts/dev.sh — 문법 검사 통과)" bash -c "test -x '$A/scripts/dev.sh' && bash -n '$A/scripts/dev.sh'"
check "compose 에 로컬 S3(profile s3)와 버킷 준비 서비스가 있다 — 프론트 업로드를 시험하는 데 필요하다" bash -c "grep -q '^  s3:' '$A/docker-compose.yml' && grep -q '^  s3-init:' '$A/docker-compose.yml' && grep -q 'profiles: \\[s3\\]' '$A/docker-compose.yml'"
check "compose 프로젝트 이름이 새 이름이다 — 폴더 이름(api)을 쓰면 다른 프로젝트의 컨테이너 · 볼륨과 섞인다" has_line '^name: acme$' "$A/docker-compose.yml"
check "storage-s3 를 고르지 않으면 application-local.yml 에 S3 설정이 붙지 않는다" lacks_line 'storage-s3' "$A/apps/api/src/main/resources/application-local.yml"
check "배포 선언이 따라오고 name · image · env_prefix 가 새 접두사다 (deploy/app.yaml)" bash -c "grep -Eq '^name: acme( |\$)' '$A/deploy/app.yaml' && grep -q '^image: acme ' '$A/deploy/app.yaml' && grep -q '^image_local: true' '$A/deploy/app.yaml' && grep -q '^env_prefix: ACME' '$A/deploy/app.yaml'"
check "배포 선언의 DB · Redis 는 고른 모듈을 따른다 (postgres · redis false)" bash -c "grep -q '^db: postgres' '$A/deploy/app.yaml' && grep -q '^redis: false' '$A/deploy/app.yaml'"
check "배포 선언에 skeleton · SKELETON 흔적이 없다 (스위치 이름은 ACME_ENV)" bash -c "! grep -i 'skeleton' '$A/deploy/app.yaml' | grep -v 'react-skeleton' | grep -q . && grep -q 'ACME_ENV: prod' '$A/deploy/app.yaml'"
check "배포 선언에서 고르지 않은 모듈의 비밀 설명이 지워진다 (storage-s3 · payment-toss), 쓰는 모듈(auth)은 남는다" bash -c "! grep -q '\[storage-s3\]\|\[storage\]\|\[payment-toss\]\|\[redis-core\]' '$A/deploy/app.yaml' && grep -q '\[auth\]' '$A/deploy/app.yaml'"
check "배포 선언은 compose · Caddyfile · cloudflared · 백업을 만들지 않는다 (플랫폼 몫) — deploy/ 에는 선언과 Cloud Run 틀(cloudrun/)만" bash -c "test ! -e '$A/deploy/docker-compose.yml' && test ! -e '$A/deploy/Caddyfile' && test ! -e '$A/deploy/cloudflared' && [ \"\$(ls '$A/deploy' | tr '\n' ' ')\" = 'app.yaml cloudrun ' ]"
check "이미지 워크플로는 보류 — 따라오지만 수동 실행(workflow_dispatch)만 트리거한다 (태그 · 브랜치 푸시 없음 · latest 없음)" bash -c "grep -q 'workflow_dispatch:' '$A/.github/workflows/image.yml' && ! grep -q \"tags: \\['v\" '$A/.github/workflows/image.yml' && ! grep -q 'branches' '$A/.github/workflows/image.yml' && ! grep -Eq '^  push:' '$A/.github/workflows/image.yml' && ! grep -q ':latest' '$A/.github/workflows/image.yml'"
check "배포 후 점검 스크립트가 따라온다 (문법 검사 통과)" bash -c "test -x '$A/scripts/post-deploy-check.sh' && bash -n '$A/scripts/post-deploy-check.sh'"
check "계약 테스트 스크립트와 그 CI 가 따라온다 (문법 검사 통과)" bash -c "test -x '$A/scripts/test-deploy-contract.sh' && bash -n '$A/scripts/test-deploy-contract.sh' && test -f '$A/.github/workflows/deploy-contract.yml'"
check "계약 스크립트의 secret_env / contract_env 는 자기를 부르지 않고 출력이 끝난다 (비밀 한 쌍, DB 세 쌍 + 비밀)" deploy_env_shape "$A/scripts/test-deploy-contract.sh"
check "Dockerfile 은 APP 인자를 받는다 (api 가 기본)" has_line '^ARG APP=api' "$A/Dockerfile"
check "배포 가드 · Redis 환경변수 테스트가 새 접두사로 찍힌다 — 접두사가 따라간다" bash -c "grep -rq 'skeleton.env\|acme.env' '$A/modules/platform/src/test' && ! grep -rq 'SKELETON_' '$A/modules/platform/src/test' '$A/modules/auth/src/test'"
check_docs_links "기본 조합(결제 없음)의 문서 링크가 모두 풀린다 — 결제 문서로 가는 링크가 남지 않는다" "$A"
check "소스 레포는 건드리지 않는다" bash -c "[ -z \"\$(find '$SRC' -newer '$MARKER' -type f -not -path '*/build/*' -not -path '*/.gradle/*' -not -path '*/.kotlin/*' -not -path '*/.git/*' -not -path '*/node_modules/*' 2>/dev/null | head -1)\" ]"

echo "== 3. --modules job-queue-jdbc,notification-mail,storage-s3,scheduler"
B="$TMP/b"
expect_exit 0 "조합 2 를 찍는다" stamp "$B" --modules job-queue-jdbc,notification-mail,storage-s3,scheduler
grep -q 'crypto (compile-only for storage-s3' <<<"$LAST_OUTPUT" && pass "crypto 는 storage-s3 의 컴파일 전용 의존으로 안내된다 (런타임 전이 없음)" || fail "crypto 가 컴파일 전용이라는 안내가 없다"
for m in job-queue-jdbc notification-mail storage-s3 scheduler storage crypto; do
  check "모듈 $m 이 포함된다 (요청했거나 닫힘으로 따라왔다)" bash -c "grep -q 'include(\":modules:$m\")' '$B/settings.gradle.kts' && test -d '$B/modules/$m'"
done
check "닫히지 않는 모듈은 없다 (redis-core)" bash -c "! grep -q 'redis-core' '$B/settings.gradle.kts'"
for m in job-queue-jdbc notification-mail storage-s3 scheduler; do
  check "apps/api 의존성에 $m 한 줄이 생긴다" has_line "implementation\\(project\\(\":modules:$m\"\\)\\)" "$B/apps/api/build.gradle.kts"
done
check "닫힘으로 따라온 모듈은 앱 의존성에 줄을 더하지 않는다 (crypto)" lacks_line 'modules:crypto' "$B/apps/api/build.gradle.kts"
check "dbTestModules 는 선택된 DB 모듈만 남는다" has_line 'val dbTestModules = setOf\(":modules:account-jdbc", ":modules:auth-session-jdbc", ":modules:job-queue-jdbc", ":modules:legal-jdbc"\)' "$B/build.gradle.kts"
check "application.yml 에 표시된 모듈 블록 구역이 생긴다" has_line 'new-project: module config blocks' "$B/apps/api/src/main/resources/application.yml"
check "블록은 주석이고 접두사가 새 이름이다" has_line '^# acme:$' "$B/apps/api/src/main/resources/application.yml"
check "storage-s3 블록이 들어 있다" has_line '^#     bucket: ""' "$B/apps/api/src/main/resources/application.yml"
check "블록을 붙인 yml 이 여전히 유효하다 (주석뿐이라 키가 늘지 않는다)" bash -c "! grep -E '^[a-z]' '$B/apps/api/src/main/resources/application.yml' | sort | uniq -d | grep -q ."
check "starter 테스트의 부재 단언에서 S3 · 메일이 빠진다" bash -c "! grep -q 'awssdk.services.s3.S3Client\|jakarta.mail.Session' '$B/apps/api/src/test/kotlin/com/acme/shop/app/api/StarterCompositionIntegrationTest.kt'"
check "starter 테스트의 부재 단언에서 나머지(Redis · Kafka · JPA)는 남는다" bash -c "grep -q 'RedisTemplate' '$B/apps/api/src/test/kotlin/com/acme/shop/app/api/StarterCompositionIntegrationTest.kt'"
check "storage-s3 를 고르면 application-local.yml 에 로컬 S3 설정(버킷 · 엔드포인트 · 키)이 새 접두사로 붙는다" bash -c "grep -q '^acme:' '$B/apps/api/src/main/resources/application-local.yml' && grep -q 'endpoint-override: http://localhost:8333' '$B/apps/api/src/main/resources/application-local.yml' && grep -q 'bucket: app' '$B/apps/api/src/main/resources/application-local.yml'"
check "붙은 application-local.yml 에 skeleton 흔적이 없다" bash -c "! grep -qi 'skeleton' '$B/apps/api/src/main/resources/application-local.yml'"
check "dev.sh 는 S3 를 쓰는 조합에서 s3 서비스를 같이 올린다" has_line 'storage-s3' "$B/scripts/dev.sh"
check "dev.sh 는 앱이 쓰는 모듈로 인프라를 정한다 — storage-s3 를 고른 조합은 postgres + s3" bash -c "[ \"\$(DEV_DRY_RUN=1 APP=api bash -c 'cd \"$B\" && bash scripts/dev.sh' 2>&1 | tail -1)\" = 'infra: postgres s3=1 app=api' ]"
check "dev.sh 는 기본 조합에서 s3 를 올리지 않는다" bash -c "[ \"\$(DEV_DRY_RUN=1 bash -c 'cd \"$A\" && bash scripts/dev.sh' 2>&1 | tail -1)\" = 'infra: postgres s3=0 app=api' ]"
check "dev.sh 는 소스 레포(두 DB 모듈이 다 있다)에서도 스타터 apps/api 에 postgres 를 고른다 — 폴더 존재로 고르면 mysql 이 된다" bash -c "[ \"\$(DEV_DRY_RUN=1 bash -c 'cd \"$SRC\" && bash scripts/dev.sh' 2>&1 | tail -1)\" = 'infra: postgres s3=0 app=api' ]"
check "dev.sh APP=sample 은 postgres + s3" bash -c "[ \"\$(DEV_DRY_RUN=1 APP=sample bash -c 'cd \"$SRC\" && bash scripts/dev.sh' 2>&1 | tail -1)\" = 'infra: postgres s3=1 video=1 app=sample' ]"
check "persistence-jooq 가 없으니 그 모듈이 읽던 형제 폴더 문제도 없다" test ! -e "$B/modules/persistence-jooq"
check "배포 선언에 고른 모듈(storage-s3 · notification-mail)의 비밀 설명이 남고 고르지 않은 모듈(payment-toss)은 없다" bash -c "grep -q '\[storage-s3\] (env:) ACME_STORAGE_S3_BUCKET' '$B/deploy/app.yaml' && grep -q 'ACME_STORAGE_WEB_KEY_SECRET' '$B/deploy/app.yaml' && grep -q '\[notification-mail\]' '$B/deploy/app.yaml' && ! grep -q '\[payment-toss\]' '$B/deploy/app.yaml'"

echo "== 4. --db mysql --modules job-queue-jdbc,alert-jdbc"
C="$TMP/c"
expect_exit 0 "조합 3 을 찍는다" stamp "$C" --db mysql --modules job-queue-jdbc,alert-jdbc
for m in alert alert-jdbc job-queue-jdbc notification-mail; do
  check "alert-jdbc 를 고르면 $m 이 따라온다 (alert · 컴파일 전용 연동 모듈의 닫힘)" bash -c "grep -q 'include(\":modules:$m\")' '$C/settings.gradle.kts' && test -d '$C/modules/$m'"
done
check "alert-jdbc 의 MySQL 마이그레이션이 남고 PostgreSQL 것은 앱 클래스패스 밖이다" bash -c "ls '$C/modules/alert-jdbc/src/main/resources/db/migration/mysql/' | grep -q alerts"
check "dbTestModules 에 alert-jdbc 가 들어간다" has_line 'val dbTestModules = setOf\(":modules:account-jdbc", ":modules:alert-jdbc", ":modules:auth-session-jdbc", ":modules:job-queue-jdbc", ":modules:legal-jdbc"\)' "$C/build.gradle.kts"
check "--db mysql 이면 배포 선언의 db 가 mysql 이다" has_line '^db: mysql' "$C/deploy/app.yaml"
check "db-postgresql 모듈이 사라지고 db-mysql 이 들어온다" bash -c "grep -q 'include(\":modules:db-mysql\")' '$C/settings.gradle.kts' && ! grep -q 'db-postgresql' '$C/settings.gradle.kts' && test ! -e '$C/modules/db-postgresql'"
check "dev.sh 는 mysql 조합에서 mysql 컨테이너를 고른다" bash -c "[ \"\$(DEV_DRY_RUN=1 bash -c 'cd \"$C\" && bash scripts/dev.sh' 2>&1 | tail -1)\" = 'infra: mysql s3=0 app=api' ]"
check "apps/api 가 db-mysql 을 쓴다" bash -c "grep -q 'project(\":modules:db-mysql\")' '$C/apps/api/build.gradle.kts' && ! grep -q 'project(\":modules:db-postgresql\")\|testcontainers-postgresql' '$C/apps/api/build.gradle.kts'"
check "apps/api 테스트 컨테이너가 MySQL 이다" has_line 'MySQLContainer' "$C/apps/api/src/test/kotlin/com/acme/shop/app/api/TestcontainersConfiguration.kt"
check "datasource URL 이 MySQL 이다" has_line 'jdbc:mysql://localhost:3306/app' "$C/apps/api/src/main/resources/application.yml"
check "첫 마이그레이션이 mysql 폴더에 있다" test -f "$C/apps/api/src/main/resources/db/migration/mysql/V20261005000000__init.sql"
# 마이그레이션 잠금 — 찍힌 프로젝트는 자기 파일로 잠금을 새로 만든다: 빠진 모듈 · 다른 방언의 줄은 없고 모든 파일이 잠겨 있다 (docs/schema-management.md)
check "찍은 프로젝트(mysql)의 마이그레이션 잠금이 맞다 (migrations-lock.pl --check)" bash -c "cd '$C' && perl scripts/migrations-lock.pl --check"
check "mysql 잠금에 앱의 mysql init 이 있고 앱의 postgresql 줄은 없다 (모듈은 두 방언 폴더를 다 싣는다)" bash -c "grep -q 'apps/api/src/main/resources/db/migration/mysql/V20261005000000__init.sql' '$C/migrations.lock' && ! grep -q 'apps/api/.*/postgresql/' '$C/migrations.lock'"
check "mysql 잠금에 고르지 않은 모듈(board-jdbc)의 줄이 없다" bash -c "! grep -q 'board-jdbc' '$C/migrations.lock'"
check "postgresql 마이그레이션 폴더는 앱에서 사라진다" test ! -e "$C/apps/api/src/main/resources/db/migration/postgresql"
check "루트 DB 테스트 묶음은 mysqlTest 만 남는다" bash -c "grep -q '\"mysqlTest\" to' '$C/build.gradle.kts' && ! grep -q '\"postgresTest\" to' '$C/build.gradle.kts'"
check "postgres 전용 테스트 소스는 지워진다" test ! -e "$C/modules/job-queue-jdbc/src/postgresTest"
check "compose 는 mysql 이 기본 서비스, postgres 는 없다" bash -c "grep -q '^  mysql:' '$C/docker-compose.yml' && ! grep -q '^  postgres:' '$C/docker-compose.yml' && ! grep -q 'profiles: \[mysql\]' '$C/docker-compose.yml'"
check ".env.example 의 datasource URL 이 MySQL 이다" has_line '^SPRING_DATASOURCE_URL=jdbc:mysql://localhost:3306/app' "$C/.env.example"

echo "== 5. 같은 모듈을 두 번 주거나 순서가 달라도 결과가 같다"
D="$TMP/d"
expect_exit 0 "중복 · 공백이 있는 --modules" stamp "$D" --modules "scheduler, scheduler,storage-s3"
check "중복 요청은 한 줄만 더한다" bash -c "[ \"\$(grep -c 'modules:scheduler' '$D/apps/api/build.gradle.kts')\" = 1 ]"

echo "== 6. persistence-jooq (다른 모듈에 기대지 않는다: 방언 모듈도 테스트용으로 끌고 오지 않는다)"
E="$TMP/e"
expect_exit 0 "persistence-jooq 를 MySQL 로 찍는다" stamp "$E" --db mysql --modules persistence-jooq
JOOQ_OUTPUT="$LAST_OUTPUT"
check "persistence-jooq 가 포함된다" bash -c "grep -q 'include(\":modules:persistence-jooq\")' '$E/settings.gradle.kts'"
check "MySQL 조합에 db-postgresql 이 따라오지 않는다" bash -c "! grep -q 'db-postgresql' '$E/settings.gradle.kts' && test ! -e '$E/modules/db-postgresql'"
grep -q 'tests of persistence-jooq need' <<<"$JOOQ_OUTPUT" && fail "persistence-jooq 테스트가 다른 모듈을 요구한다고 안내한다" || pass "테스트용 모듈 의존 안내가 없다"
check "main 에는 예시 DDL 이 없다 (src/test/resources 에 있다)" bash -c "test ! -e '$E/modules/persistence-jooq/src/main/resources/db' && test -f '$E/modules/persistence-jooq/src/test/resources/db/jooq-probe-postgresql.sql'"
F="$TMP/f"
expect_exit 0 "persistence-jooq + 형제 마이그레이션 모듈을 찍는다" stamp "$F" --modules persistence-jooq,job-queue-jdbc,notification-jdbc

echo "== 7. --with-sample (샘플 앱 \"Notes\" 은 요청할 때만 남는다)"
G="$TMP/g"
expect_exit 0 "조합 5 를 찍는다 (rename 잔여 검사 포함)" stamp "$G" --with-sample
want=":apps:api :apps:sample :modules:account :modules:account-jdbc :modules:account-password :modules:alert :modules:alert-jdbc :modules:api-key :modules:api-key-jdbc :modules:auth :modules:auth-magic-link :modules:auth-mfa :modules:auth-mfa-jdbc :modules:auth-password :modules:auth-session :modules:auth-session-jdbc :modules:auth-social :modules:auth-social-apple :modules:auth-social-google :modules:auth-social-kakao :modules:auth-social-naver :modules:auth-social-oidc :modules:auth-social-x :modules:auth-web-handoff :modules:author-profile :modules:author-profile-jdbc :modules:authz :modules:authz-jdbc :modules:badge :modules:badge-jdbc :modules:board :modules:board-jdbc :modules:booking :modules:booking-jdbc :modules:campaign :modules:campaign-jdbc :modules:captcha-turnstile :modules:catalog :modules:catalog-jdbc :modules:coupon :modules:coupon-jdbc :modules:crypto :modules:dashboard :modules:dashboard-cloudflare :modules:dashboard-ga :modules:dashboard-jdbc :modules:db-postgresql :modules:idempotency :modules:idempotency-jdbc :modules:inquiry :modules:inquiry-jdbc :modules:inquiry-read :modules:job-queue-jdbc :modules:json :modules:legal :modules:legal-jdbc :modules:migration :modules:migration-flyway :modules:moderation :modules:moderation-jdbc :modules:notification :modules:notification-broadcast :modules:notification-broadcast-jdbc :modules:notification-fcm :modules:notification-jdbc :modules:notification-legal :modules:notification-mail :modules:notification-push :modules:notification-push-jdbc :modules:notification-push-legal :modules:notification-sse :modules:notification-webpush :modules:payment :modules:payment-appstore :modules:payment-googleplay :modules:payment-iap :modules:payment-jdbc :modules:payment-kakaopay :modules:payment-naverpay :modules:payment-paddle :modules:payment-toss :modules:persistence-jdbc :modules:platform :modules:point :modules:point-jdbc :modules:redis-core :modules:review :modules:review-jdbc :modules:reward :modules:reward-jdbc :modules:scheduler :modules:search :modules:search-jdbc :modules:storage :modules:storage-image :modules:storage-image-imageio :modules:storage-image-jdbc :modules:storage-s3 :modules:time :modules:user-block :modules:user-block-jdbc :modules:video :modules:video-jdbc :modules:waiting-room :modules:waiting-room-jdbc :modules:workspace :modules:workspace-jdbc"
got="$(includes "$G/settings.gradle.kts")"
[ "$got" = "$want" ] && pass "settings.gradle.kts 는 스타터 + 샘플 앱의 모듈과 그 닫힘을 포함한다" || fail "settings includes: [$got] expected [$want]"
check "샘플 앱 소스가 새 패키지로 옮겨진다" test -f "$G/apps/sample/src/main/kotlin/com/acme/shop/app/sample/SampleApplication.kt"
check "샘플 앱의 설정 루트 키가 새 접두사다 (acme:) — skeleton: 이 남으면 설정이 조용히 무시된다" bash -c "grep -q '^acme:' '$G/apps/sample/src/main/resources/application.yml' && ! grep -q '^skeleton:' '$G/apps/sample/src/main/resources/application.yml' '$G/apps/sample/src/main/resources/application-local.yml'"
check "샘플 문서 · 실행 스크립트가 남고 안내 문서의 표식 줄만 지워진다" bash -c "test -f '$G/docs/sample.md' && test -x '$G/scripts/dev-sample.sh' && test -x '$G/scripts/sample-e2e-backend.sh' && grep -q 'apps/sample' '$G/apps/AGENTS.md' && ! grep -q 'sample:start\|sample:end' '$G/AGENTS.md' '$G/apps/AGENTS.md' '$G/README.md'"
check "스타터 apps/api 는 그대로다 — 샘플 앱의 모듈을 얹지 않는다" bash -c "! grep -q 'storage-s3\|notification\|idempotency\|board\|magic-link' '$G/apps/api/build.gradle.kts'"
check "스타터 테스트의 부재 단언(S3 클라이언트)은 그대로다 — 스타터 클래스패스에는 여전히 없다" has_line 'software.amazon.awssdk.services.s3.S3Client' "$G/apps/api/src/test/kotlin/com/acme/shop/app/api/StarterCompositionIntegrationTest.kt"
check "스타터 설정에 샘플 모듈의 설정 블록이 붙지 않는다" lacks_line 'new-project: module config blocks' "$G/apps/api/src/main/resources/application.yml"
check "dbTestModules 에 샘플이 쓰는 DB 모듈이 들어간다" has_line 'val dbTestModules = setOf\(":modules:account-jdbc", ":modules:alert-jdbc", ":modules:api-key-jdbc", ":modules:auth-mfa-jdbc", ":modules:auth-session-jdbc", ":modules:author-profile-jdbc", ":modules:authz-jdbc", ":modules:badge-jdbc", ":modules:board-jdbc", ":modules:booking-jdbc", ":modules:campaign-jdbc", ":modules:catalog-jdbc", ":modules:coupon-jdbc", ":modules:dashboard-jdbc", ":modules:idempotency-jdbc", ":modules:inquiry-jdbc", ":modules:job-queue-jdbc", ":modules:legal-jdbc", ":modules:moderation-jdbc", ":modules:notification-broadcast-jdbc", ":modules:notification-jdbc", ":modules:notification-push-jdbc", ":modules:payment-jdbc", ":modules:point-jdbc", ":modules:review-jdbc", ":modules:reward-jdbc", ":modules:search-jdbc", ":modules:storage-image-jdbc", ":modules:user-block-jdbc", ":modules:video-jdbc", ":modules:waiting-room-jdbc", ":modules:workspace-jdbc"\)' "$G/build.gradle.kts"
check "dev.sh 는 APP=sample 을 알고 문법 검사를 통과한다" bash -c "grep -q 'APP' '$G/scripts/dev.sh' && bash -n '$G/scripts/dev.sh' && bash -n '$G/scripts/dev-sample.sh' && bash -n '$G/scripts/sample-e2e-backend.sh'"

echo "== 7b. --modules auth-social-oidc,auth-social-x (글로벌 소셜: LINE · X · 그 외 OIDC)"
SG="$TMP/sg"
expect_exit 0 "글로벌 소셜 조합을 찍는다 (rename 잔여 검사 포함)" stamp "$SG" --modules auth-social-oidc,auth-social-x
check "oidc · x 와 닫힘(auth-social)이 포함되고 고르지 않은 제공자(kakao)는 없다" bash -c "grep -q 'include(\":modules:auth-social-oidc\")' '$SG/settings.gradle.kts' && grep -q 'include(\":modules:auth-social-x\")' '$SG/settings.gradle.kts' && grep -q 'include(\":modules:auth-social\")' '$SG/settings.gradle.kts' && ! grep -q 'auth-social-kakao' '$SG/settings.gradle.kts'"
check "두 모듈의 문서 쪽 · 설정 블록이 따라온다" bash -c "test -f '$SG/docs/modules/auth-social-oidc.md' && test -f '$SG/docs/modules/auth-social-x.md' && test -f '$SG/docs/config/modules/auth-social-oidc.yml' && test -f '$SG/docs/config/modules/auth-social-x.yml'"

echo "== 8. --modules board,board-jdbc (게시판 — board 는 저장소를 모르고 board-jdbc 가 포트를 구현한다)"
H="$TMP/h"
expect_exit 0 "조합 6 을 찍는다 (rename 잔여 검사 포함)" stamp "$H" --modules board,board-jdbc
grep -q 'notification (compile-only for board' <<<"$LAST_OUTPUT" && pass "notification 은 board 의 컴파일 전용 의존으로 안내된다 (런타임 전이 없음)" || fail "notification 이 컴파일 전용이라는 안내가 없다"
for m in board board-jdbc notification idempotency; do
  check "모듈 $m 이 포함된다 (요청했거나 닫힘으로 따라왔다)" bash -c "grep -q 'include(\":modules:$m\")' '$H/settings.gradle.kts' && test -d '$H/modules/$m'"
done
for m in board board-jdbc; do
  check "apps/api 의존성에 $m 한 줄이 생긴다" has_line "implementation\\(project\\(\":modules:$m\"\\)\\)" "$H/apps/api/build.gradle.kts"
done
check "닫힘으로 따라온 컴파일 전용 모듈은 앱 의존성에 줄을 더하지 않는다 (notification · idempotency)" bash -c "! grep -q 'modules:notification\|modules:idempotency' '$H/apps/api/build.gradle.kts'"
check "dbTestModules 에 board-jdbc 가 들어간다 (src/dbTest 가 있는 모듈 전부)" has_line 'val dbTestModules = setOf\(":modules:account-jdbc", ":modules:auth-session-jdbc", ":modules:board-jdbc", ":modules:job-queue-jdbc", ":modules:legal-jdbc"\)' "$H/build.gradle.kts"
check "게시판 문서 쪽과 설정 블록이 남고 새 접두사로 붙는다" bash -c "test -f '$H/docs/modules/board.md' && test -f '$H/docs/modules/board-jdbc.md' && grep -q '^# acme.board\|^#   board:' '$H/apps/api/src/main/resources/application.yml' && grep -q 'acme.board' '$H/modules/board/src/main/kotlin/com/acme/shop/board/BoardProperties.kt'"
check "찍은 프로젝트에 skeleton 이름 흔적이 없다 (BoardController 경로 속성 포함)" bash -c "! grep -rq 'skeleton\.board' '$H/modules/board/src/main'"
I="$TMP/i"
expect_exit 0 "board 만 요청하면 찍히되 board-jdbc 를 더하라고 알려 준다" stamp "$I" --modules board
grep -q 'board has no storage of its own' <<<"$LAST_OUTPUT" && pass "저장소 없음 안내가 나온다" || fail "board 만 요청했는데 board-jdbc 안내가 없다"

echo "== 8b. --modules author-profile,author-profile-jdbc (작성자 프로필 — author-profile 은 저장소를 모르고 author-profile-jdbc 가 포트를 구현한다)"
AP="$TMP/ap"
expect_exit 0 "작성자 프로필 조합을 찍는다 (rename 잔여 검사 포함)" stamp "$AP" --modules author-profile,author-profile-jdbc
for m in author-profile author-profile-jdbc account; do
  check "모듈 $m 이 포함된다" bash -c "grep -q 'include(\":modules:$m\")' '$AP/settings.gradle.kts' && test -d '$AP/modules/$m'"
done
for m in author-profile author-profile-jdbc; do
  check "apps/api 의존성에 $m 한 줄이 생긴다" has_line "implementation\\(project\\(\":modules:$m\"\\)\\)" "$AP/apps/api/build.gradle.kts"
done
check "dbTestModules 에 author-profile-jdbc 가 들어간다 (src/dbTest 가 있는 모듈)" has_line '":modules:author-profile-jdbc"' "$AP/build.gradle.kts"
check "두 모듈의 문서 쪽과 설정 블록이 남고 코드의 설정 접두사가 새 이름이다" bash -c "test -f '$AP/docs/modules/author-profile.md' && test -f '$AP/docs/modules/author-profile-jdbc.md' && grep -q '^#   author-profile:' '$AP/apps/api/src/main/resources/application.yml' && grep -q 'acme.author-profile' '$AP/modules/author-profile/src/main/kotlin/com/acme/shop/authorprofile/AuthorProfileProperties.kt'"
check "프론트 계약 문서(docs/author-profile-http-contract.md)는 모듈을 고르면 남는다" test -f "$AP/docs/author-profile-http-contract.md"
check "두 모듈의 main 소스에 skeleton.author-profile 이름 흔적이 없다 (컨트롤러 경로 속성 포함)" bash -c "! grep -rq 'skeleton\.author-profile' '$AP/modules/author-profile/src/main' '$AP/modules/author-profile-jdbc/src/main'"
check "카탈로그에 두 항목이 남고 접두사가 새 이름이다" bash -c "grep -q '\"path\": \"modules/author-profile\"' '$AP/capabilities.json' && grep -q '\"path\": \"modules/author-profile-jdbc\"' '$AP/capabilities.json' && grep -q '\"acme.author-profile\"' '$AP/capabilities.json' && cd '$AP' && perl scripts/build-capabilities.pl --check"
check "고르지 않은 기본 프로젝트에는 모듈 · 문서 · 카탈로그 항목 · 설정 · 가지치기 뒤 깨질 링크가 없다" bash -c "test ! -e '$A/docs/modules/author-profile.md' && ! grep -rq '](.*modules/author-profile' '$A/docs/accounts.md' '$A/docs/errors.md' && ! grep -q '\"path\": \"modules/author-profile\"' '$A/capabilities.json' && test ! -e '$A/modules/author-profile' && ! grep -rq 'author-profile' '$A/settings.gradle.kts' '$A/apps/api/build.gradle.kts' && test ! -e '$A/docs/author-profile-http-contract.md'"
APN="$TMP/apn"
expect_exit 0 "author-profile 만 요청하면 찍히되 author-profile-jdbc 를 더하라고 알려 준다" stamp "$APN" --modules author-profile
grep -q 'author-profile has no storage of its own' <<<"$LAST_OUTPUT" && pass "저장소 없음 안내가 나온다" || fail "author-profile 만 요청했는데 author-profile-jdbc 안내가 없다"

echo "== 8c. --modules payment,payment-jdbc,payment-toss (결제 장부 — payment 는 저장소를 모르고 payment-jdbc 가 포트와 표를 가진다)"
PJ="$TMP/pj"
expect_exit 0 "결제 장부 조합을 찍는다 (rename 잔여 검사 포함)" stamp "$PJ" --modules payment,payment-jdbc,payment-toss
for m in payment payment-jdbc payment-toss job-queue-jdbc; do
  check "모듈 $m 이 포함된다" bash -c "grep -q 'include(\":modules:$m\")' '$PJ/settings.gradle.kts' && test -d '$PJ/modules/$m'"
done
for m in payment payment-jdbc payment-toss; do
  check "apps/api 의존성에 $m 한 줄이 생긴다" has_line "implementation\\(project\\(\":modules:$m\"\\)\\)" "$PJ/apps/api/build.gradle.kts"
done
check "dbTestModules 에 payment-jdbc 가 들어간다 (src/dbTest 가 있는 모듈 전부)" has_line '":modules:payment-jdbc"' "$PJ/build.gradle.kts"
check "payment 의 testFixtures(저장소 계약 시험 · 가짜 결제사)가 새 패키지 이름으로 찍힌다 — payment-jdbc 시험이 쓴다" bash -c "test -f '$PJ/modules/payment/src/testFixtures/kotlin/com/acme/shop/payment/testing/PaymentLedgerStoreContract.kt' && grep -q 'testFixtures(project(\":modules:payment\"))' '$PJ/modules/payment-jdbc/build.gradle.kts'"
check "DB 시험 도우미(db-postgresql 의 testFixtures)가 새 패키지 이름으로 찍히고 루트 build.gradle.kts 가 끼운다 — 모든 -jdbc 모듈의 시험이 쓴다" bash -c "grep -q '^package com.acme.shop.persistence.testing' '$PJ/modules/db-postgresql/src/testFixtures/kotlin/com/acme/shop/persistence/testing/DbTestcontainers.kt' && grep -q 'testFixtures(project(dialectModule))' '$PJ/build.gradle.kts'"
check "payment-jdbc 의 마이그레이션(두 벤더 중 방언 모듈이 고른 쪽 포함)이 있고 잠금에 올라 있다" bash -c "test -f '$PJ'/modules/payment-jdbc/src/main/resources/db/migration/postgresql/V*__payment_ledger.sql && grep -q 'modules/payment-jdbc/src/main/resources/db/migration/postgresql/V.*__payment_ledger.sql' '$PJ/migrations.lock'"
check "자동설정 이름이 새 패키지로 바뀌어도 payment 의 afterName 과 맞는다 (payment 쪽 문자열과 payment-jdbc 클래스가 같이 찍힌다)" bash -c "grep -q 'com.acme.shop.payment.jdbc.PaymentJdbcAutoConfiguration' '$PJ/modules/payment/src/main/kotlin/com/acme/shop/payment/PaymentLedgerAutoConfiguration.kt' && grep -q 'com.acme.shop.payment.jdbc.PaymentJdbcAutoConfiguration' '$PJ/modules/payment-jdbc/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports'"
check "카탈로그에 payment-jdbc 항목이 남고 생성물이 맞다" bash -c "grep -q '\"path\": \"modules/payment-jdbc\"' '$PJ/capabilities.json' && cd '$PJ' && perl scripts/build-capabilities.pl --check"
PO="$TMP/po"
expect_exit 0 "payment-toss 만 요청하면 payment 가 따라오되 payment-jdbc 를 더하라고 알려 준다" stamp "$PO" --modules payment-toss
grep -q 'payment alone is the provider facade' <<<"$LAST_OUTPUT" && pass "장부 없음 안내가 나온다" || fail "payment 만 골랐는데 payment-jdbc 안내가 없다"
check "결제 계약 문서(docs/payment-http-contract.md)는 payment 를 고른 프로젝트에만 남는다" bash -c "test -f '$PJ/docs/payment-http-contract.md' && test -f '$PO/docs/payment-http-contract.md' && test ! -e '$A/docs/payment-http-contract.md' && ! grep -rq '](.*payment-http-contract' '$A/docs/errors.md'"
check "토스 손 시험 도구(scripts/payment-webhook.sh)와 real-provider-setup.md 의 토스 절(§11)은 payment-toss 를 고른 프로젝트에만 남는다 — 안 고르면 죽은 링크도 카탈로그 항목도 없다" bash -c "test -f '$PJ/scripts/payment-webhook.sh' && grep -q '^## 11\\. ' '$PJ/docs/real-provider-setup.md' && grep -q 'script-payment-webhook' '$PJ/capabilities.json' && test -f '$PO/scripts/payment-webhook.sh' && test ! -e '$A/scripts/payment-webhook.sh' && ! grep -q '^## 11\\. ' '$A/docs/real-provider-setup.md' && ! grep -q 'payment-webhook' '$A/capabilities.json' '$A/docs/capabilities.md' && ! grep -rq 'payment-webhook.sh\|payment-toss.md\|payment-http-contract.md' '$A/docs/real-provider-setup.md' '$A/.env.example'"
check "payment 만 고르면 표가 없다 — payment-jdbc 모듈 · 문서 · 마이그레이션 잠금 줄 · dbTest 등록이 모두 없다" bash -c "test ! -e '$PO/modules/payment-jdbc' && test ! -e '$PO/docs/modules/payment-jdbc.md' && ! grep -q 'payment-jdbc\|payment_ledger' '$PO/migrations.lock' '$PO/build.gradle.kts' '$PO/settings.gradle.kts' && ! find '$PO' -name 'V*payment_ledger*' | grep -q ."
check "payment 만 고른 프로젝트의 카탈로그 생성물이 맞다" bash -c "cd '$PO' && perl scripts/build-capabilities.pl --check"
check_docs_links "payment-toss 만 고른 조합의 문서 링크가 모두 풀린다 — payment.md 가 없는 payment-jdbc.md 로 링크하지 않는다" "$PO"
check_docs_links "결제 장부 조합(payment · payment-jdbc · payment-toss)의 문서 링크가 모두 풀린다" "$PJ"
PS="$TMP/ps"
expect_exit 0 "토스 없는 결제 조합을 찍는다 (payment · payment-jdbc · payment-stripe)" stamp "$PS" --modules payment,payment-jdbc,payment-stripe
check_docs_links "토스 없는 결제 조합의 문서 링크가 모두 풀린다 — payment.md 가 payment-toss.md 로 링크하지 않는다" "$PS"
check "토스 없는 결제 조합에 payment-toss 문서 · 모듈이 없다" bash -c "test ! -e '$PS/docs/modules/payment-toss.md' && test ! -e '$PS/modules/payment-toss'"
check "토스 없는 결제 조합에는 토스 손 시험 도구 · 토스 절(§11)도 없다 (payment 는 있어도 payment-toss 가 없다)" bash -c "test ! -e '$PS/scripts/payment-webhook.sh' && ! grep -q '^## 11\\. ' '$PS/docs/real-provider-setup.md' && ! grep -q 'payment-toss.md\|payment-webhook.sh' '$PS/docs/real-provider-setup.md' && test -f '$PS/docs/payment-http-contract.md'"
check "토스 없는 결제 조합의 안내 문서(real-provider-setup.md)에 §11 · 토스가 남지 않는다 — 제목 · 목차 줄 · 본문 · 표식이 모두 없다" bash -c "! grep -q '§11\|토스\|payment-toss:' '$PS/docs/real-provider-setup.md'"
check "토스 없는 결제 조합의 점검 스크립트 종료 문구에 §11 이 없다 (죽은 링크가 남지 않는다) — 깨끗한 환경에서 돌려 주변의 키로 진짜 토스 · 메일을 부르지 않고, 끝 줄(§6)이 실제로 나왔는지도 본다" bash -c "out=\$(cd '$PS' && env -i PATH=\"\$PATH\" HOME=\"\$HOME\" ENV_FILE=/nonexistent bash scripts/check-real-providers.sh --base-url http://127.0.0.1:1 </dev/null 2>&1); grep -qF '§6)' <<<\"\$out\" && ! grep -qF '토스는 §11' <<<\"\$out\""
check "토스 있는 결제 조합의 안내 문서에는 §11 · 토스가 있고 표식은 남지 않는다" bash -c "grep -q '§11' '$PJ/docs/real-provider-setup.md' && grep -q '토스' '$PJ/docs/real-provider-setup.md' && ! grep -q 'payment-toss:' '$PJ/docs/real-provider-setup.md'"
check "토스 없는 결제 조합으로 찍은 프로젝트에서 check-real-providers.sh --self-test 가 통과한다 (payment-webhook.sh 가 없어도)" bash -c "cd '$PS' && env -i PATH=\"\$PATH\" HOME=\"\$HOME\" bash scripts/check-real-providers.sh --self-test"
check "토스를 고른 결제 조합으로 찍은 프로젝트에서도 check-real-providers.sh --self-test 가 통과한다 — 이름 바꾸기를 거친 웹훅 구역(payment-webhook.sh)까지 돈다" bash -c "cd '$PJ' && env -i PATH=\"\$PATH\" HOME=\"\$HOME\" bash scripts/check-real-providers.sh --self-test"
check "토스 없는 결제 조합의 안내 문서에 토스 구역 밖 머리말 · 목차 · §10 이 남는다 — 제목 줄의 끝 표식이 빠져도 앞부분이 통째로 잘리지 않는다" bash -c "grep -q '^| §7 ' '$PS/docs/real-provider-setup.md' && grep -q '^## 10\\. ' '$PS/docs/real-provider-setup.md'"
check "토스 없는 결제 조합의 카탈로그 생성물이 맞다" bash -c "cd '$PS' && perl scripts/build-capabilities.pl --check"
PM="$TMP/pm"
expect_exit 0 "MySQL 로도 결제 장부 조합을 찍는다" stamp "$PM" --db mysql --modules payment,payment-jdbc,payment-toss
check "MySQL 로 찍으면 mysqlTest 묶음과 그 도우미(db-mysql 의 testFixtures)만 남고 MySQL 판 마이그레이션이 잠금에 올라 있다" bash -c "grep -q '\"mysqlTest\" to' '$PM/build.gradle.kts' && ! grep -q '\"postgresTest\" to' '$PM/build.gradle.kts' && test -d '$PM/modules/db-mysql/src/testFixtures' && test ! -e '$PM/modules/db-postgresql' && grep -q 'modules/payment-jdbc/src/main/resources/db/migration/mysql/V.*__payment_ledger.sql' '$PM/migrations.lock'"

echo "== 8d. --modules authz,authz-jdbc (운영자 역할 관리 — authz 는 저장소를 모르고 authz-jdbc 가 포트와 표를 가진다. account 에 기대지 않는다)"
AZ="$TMP/az"
expect_exit 0 "역할 관리 조합을 찍는다 (rename 잔여 검사 포함)" stamp "$AZ" --modules authz,authz-jdbc
for m in authz authz-jdbc platform; do
  check "모듈 $m 이 포함된다" bash -c "grep -q 'include(\":modules:$m\")' '$AZ/settings.gradle.kts' && test -d '$AZ/modules/$m'"
done
check "닫힘에 platform 만 따라오고 account 는 따라오지 않는다 (authz · authz-jdbc 의 build 파일에 account 의존이 없다)" bash -c "grep -q 'tests of authz-jdbc need platform' <<<\"\$1\" && ! grep -Eq 'account \(.*authz' <<<\"\$1\" && ! grep -q 'modules:account' '$SRC/modules/authz/build.gradle.kts' '$SRC/modules/authz-jdbc/build.gradle.kts'" _ "$LAST_OUTPUT"
check "dbTestModules 에 authz-jdbc 가 들어간다 (src/dbTest 가 있는 모듈)" has_line '":modules:authz-jdbc"' "$AZ/build.gradle.kts"
check "두 모듈의 문서 쪽 · 계약 문서 · 설정 블록 · 카탈로그 항목이 남고 접두사가 새 이름이다" bash -c "test -f '$AZ/docs/modules/authz.md' && test -f '$AZ/docs/modules/authz-jdbc.md' && test -f '$AZ/docs/authz-http-contract.md' && grep -q 'modules/authz-jdbc/' '$AZ/migrations.lock' && grep -q '\"acme.authz.admin\"' '$AZ/capabilities.json' && ! grep -q 'skeleton\.authz\.admin' '$AZ/modules/authz/src/main'"
check "authz 를 고르지 않은 기본 프로젝트에는 authz 디렉터리 · 문서 행 · 카탈로그 항목이 남지 않는다" bash -c "! ls '$A/modules' | grep -q '^authz' && ! grep -q '](authz' '$A/docs/modules/README.md' && ! test -e '$A/docs/modules/authz.md' && ! test -e '$A/docs/authz-http-contract.md' && ! grep -q '\"path\": \"modules/authz' '$A/capabilities.json' && ! grep -q 'modules/authz' '$A/migrations.lock'"
AZN="$TMP/azn"
expect_exit 0 "authz 만 요청하면 찍히되 authz-jdbc 를 더하라고 알려 준다" stamp "$AZN" --modules authz
grep -q 'authz has no storage of its own' <<<"$LAST_OUTPUT" && pass "저장소 없음 안내가 나온다" || fail "authz 만 요청했는데 authz-jdbc 안내가 없다"

echo "== 8e. --modules dashboard,dashboard-jdbc,dashboard-cloudflare,dashboard-ga (관리자 대시보드 — 카드는 다른 모듈이 기여하고, 외부 출처는 일별 표[dashboard-jdbc]에 기대지만 없어도 뜬다)"
DB="$TMP/dash"
expect_exit 0 "대시보드 조합을 찍는다 (rename 잔여 검사 포함)" stamp "$DB" --modules dashboard,dashboard-jdbc,dashboard-cloudflare,dashboard-ga
for m in dashboard dashboard-jdbc dashboard-cloudflare dashboard-ga platform; do
  check "모듈 $m 이 포함된다" bash -c "grep -q 'include(\":modules:$m\")' '$DB/settings.gradle.kts' && test -d '$DB/modules/$m'"
done
check "dbTestModules 에 dashboard-jdbc 가 들어간다 (src/dbTest 가 있는 모듈)" has_line '":modules:dashboard-jdbc"' "$DB/build.gradle.kts"
check "문서 쪽 · 계약 문서 · 설정 블록 · 카탈로그 항목이 남고 접두사가 새 이름이다" bash -c "test -f '$DB/docs/modules/dashboard.md' && test -f '$DB/docs/modules/dashboard-ga.md' && test -f '$DB/docs/dashboard-http-contract.md' && grep -q 'modules/dashboard-jdbc/' '$DB/migrations.lock' && grep -q '\"acme.dashboard\"' '$DB/capabilities.json' && grep -q '\"acme.dashboard-cloudflare\"' '$DB/capabilities.json' && cd '$DB' && perl scripts/build-capabilities.pl --check"
DC="$TMP/dashcf"
expect_exit 0 "dashboard-cloudflare 만 요청하면 찍히되 dashboard-jdbc 를 더하라고 알려 준다" stamp "$DC" --modules dashboard-cloudflare
grep -q 'add dashboard-jdbc too' <<<"$LAST_OUTPUT" && pass "일별 표 안내가 나온다" || fail "dashboard-cloudflare 만 요청했는데 dashboard-jdbc 안내가 없다"
dc_includes="$(includes "$DC/settings.gradle.kts")"
check "dashboard-cloudflare 의 닫힘에는 dashboard · platform 만 더해진다 (jdbc · ga · 다른 출처는 따라오지 않는다)" bash -c "grep -q ':modules:dashboard-cloudflare' <<<\"\$1\" && grep -q ':modules:dashboard ' <<<\"\$1 \" && grep -q ':modules:platform' <<<\"\$1\" && ! grep -q 'dashboard-jdbc\|dashboard-ga' <<<\"\$1\"" _ "$dc_includes"
check "dashboard 를 고르지 않은 기본 프로젝트에는 dashboard* 디렉터리 · 문서 행 · 카탈로그 항목 · 잠금 줄이 남지 않는다" bash -c "! ls '$A/modules' | grep -q '^dashboard' && ! grep -q '](dashboard' '$A/docs/modules/README.md' && ! test -e '$A/docs/modules/dashboard.md' && ! test -e '$A/docs/dashboard-http-contract.md' && ! grep -q '\"path\": \"modules/dashboard' '$A/capabilities.json' && ! grep -q 'modules/dashboard' '$A/migrations.lock' && ! grep -q 'DASHBOARD' '$A/deploy/app.yaml'"

echo "== 8f. --modules coupon,coupon-jdbc / point,point-jdbc / campaign,campaign-jdbc,reward,reward-jdbc (보상 모듈은 단독으로 돈다 - 서로 compileOnly 로 걸지 않는다)"
CP="$TMP/coupon"; PT="$TMP/point"; CM="$TMP/campaign"
expect_exit 0 "쿠폰 조합을 찍는다 (rename 잔여 검사 포함)" stamp "$CP" --modules coupon,coupon-jdbc
expect_exit 0 "포인트 조합을 찍는다" stamp "$PT" --modules point,point-jdbc
expect_exit 0 "이벤트 + 지급 일꾼 조합을 찍는다" stamp "$CM" --modules campaign,campaign-jdbc,reward,reward-jdbc
for m in coupon coupon-jdbc platform; do
  check "쿠폰 조합에 모듈 $m 이 포함된다" bash -c "grep -q 'include(\":modules:$m\")' '$CP/settings.gradle.kts' && test -d '$CP/modules/$m'"
done
check "쿠폰 조합은 point · campaign · reward · payment 를 끌어오지 않는다 (계약은 platform 에 있다)" bash -c "! ls '$CP/modules' | grep -Eq '^(point|campaign|reward|payment)'"
check "포인트 조합은 coupon · campaign · reward · payment 를 끌어오지 않는다" bash -c "! ls '$PT/modules' | grep -Eq '^(coupon|campaign|reward|payment)'"
check "이벤트 조합은 coupon · point 를 끌어오지 않는다 (지급기 없이도 뜬다)" bash -c "! ls '$CM/modules' | grep -Eq '^(coupon|point)'"
check "dbTestModules 에 각 -jdbc 가 들어간다 (src/dbTest 가 있는 모듈)" bash -c "grep -q '\":modules:coupon-jdbc\"' '$CP/build.gradle.kts' && grep -q '\":modules:point-jdbc\"' '$PT/build.gradle.kts' && grep -q '\":modules:campaign-jdbc\"' '$CM/build.gradle.kts' && grep -q '\":modules:reward-jdbc\"' '$CM/build.gradle.kts'"
check "문서 쪽 · 설정 블록 · 카탈로그 항목 · 잠금 줄이 남는다" bash -c "test -f '$CP/docs/modules/coupon.md' && test -f '$PT/docs/modules/point.md' && test -f '$CM/docs/modules/campaign.md' && grep -q 'modules/coupon-jdbc/' '$CP/migrations.lock' && grep -q 'modules/point-jdbc/' '$PT/migrations.lock' && grep -q 'modules/campaign-jdbc/' '$CM/migrations.lock' && cd '$CP' && perl scripts/build-capabilities.pl --check"
check "보상 모듈을 고르지 않은 기본 프로젝트에는 디렉터리 · 문서 행 · 카탈로그 항목 · 잠금 줄이 남지 않는다" bash -c "! ls '$A/modules' | grep -Eq '^(coupon|point|campaign|reward)' && ! grep -Eq '\]\((coupon|point|campaign|reward)' '$A/docs/modules/README.md' && ! grep -Eq 'modules/(coupon|point|campaign|reward)' '$A/capabilities.json' '$A/migrations.lock'"
CPN="$TMP/couponnojdbc"
expect_exit 0 "coupon 만 요청하면 찍히되 coupon-jdbc 를 더하라고 알려 준다" stamp "$CPN" --modules coupon
grep -q 'coupon has no storage of its own' <<<"$LAST_OUTPUT" && pass "저장소 없음 안내가 나온다" || fail "coupon 만 골랐는데 coupon-jdbc 안내가 없다"

echo "== 8g. --modules payment,payment-jdbc,payment-toss,catalog,catalog-jdbc (상품 · 가격 카탈로그 - 결제 계약을 구현하는 모듈은 결제 장부 옆에 선다)"
CT="$TMP/catalog"
expect_exit 0 "카탈로그 조합을 찍는다 (rename 잔여 검사 포함)" stamp "$CT" --modules payment,payment-jdbc,payment-toss,catalog,catalog-jdbc
for m in catalog catalog-jdbc payment payment-jdbc payment-toss; do
  check "카탈로그 조합에 모듈 $m 이 포함된다" bash -c "grep -q 'include(\":modules:$m\")' '$CT/settings.gradle.kts' && test -d '$CT/modules/$m'"
done
check "dbTestModules 에 catalog-jdbc 가 들어가고 마이그레이션이 잠금에 올라 있다" bash -c "grep -q '\":modules:catalog-jdbc\"' '$CT/build.gradle.kts' && grep -q 'modules/catalog-jdbc/' '$CT/migrations.lock'"
check "문서 쪽 · 설정 블록 · 카탈로그 항목이 남고 생성물이 맞다" bash -c "test -f '$CT/docs/modules/catalog.md' && test -f '$CT/docs/config/modules/catalog.yml' && grep -q '\"path\": \"modules/catalog\"' '$CT/capabilities.json' && cd '$CT' && perl scripts/build-capabilities.pl --check"
check "카탈로그를 고르지 않은 기본 프로젝트에는 catalog* 디렉터리 · 문서 행 · 카탈로그 항목 · 잠금 줄이 남지 않는다" bash -c "! ls '$A/modules' | grep -q '^catalog' && ! grep -q '](catalog' '$A/docs/modules/README.md' && ! grep -Eq 'modules/catalog' '$A/capabilities.json' '$A/migrations.lock'"

echo "== 9. --modules redis-core,redis-lock (Redis 환경변수 이름이 프로젝트 접두사를 따라간다 — 배포 계약)"
J="$TMP/j"
expect_exit 0 "redis 조합을 찍는다" stamp "$J" --modules redis-core,redis-lock
check "배포 선언의 redis 가 true 다 (redis 모듈을 골랐다)" has_line '^redis: true' "$J/deploy/app.yaml"
check "Redis 환경변수 테스트가 프로젝트 접두사(ACME_REDIS_*)로 찍힌다" bash -c "grep -q 'ACME_REDIS_SSL_ENABLED' '$J/modules/redis-core/src/test/kotlin/com/acme/shop/redis/core/RedisEnvironmentVariablesTest.kt' && grep -q 'ACME_REDIS_LOCK_ENABLED' '$J/modules/redis-lock/src/test/kotlin/com/acme/shop/redis/lock/RedisLockEnvironmentVariablesTest.kt'"
check "찍은 Redis 테스트에 SKELETON_ 이름이 남지 않는다" bash -c "! grep -rq 'SKELETON_' '$J/modules/redis-core/src/test' '$J/modules/redis-lock/src/test'"
check "배포 선언에 redis-core 안내가 남는다" has_line '\[redis-core\]' "$J/deploy/app.yaml"

# has_path <프로젝트> <경로> — 그 프로젝트의 capabilities.json 에 남은 항목(path)이 있는가 (빠진 항목은 stampedFrom 에 id · summary 만 남는다)
has_path() { grep -q "\"path\": \"$2\"" "$1/capabilities.json"; }
export -f has_path 2>/dev/null || true
echo "== 10. 카탈로그 — capabilities.json · llms.txt · docs/capabilities.md 가 찍은 프로젝트에 맞게 걸러진다"
check "스켈레톤의 카탈로그 생성물이 최신이다 (perl scripts/build-capabilities.pl --check)" bash -c "cd '$SRC' && perl scripts/build-capabilities.pl --check"
check "기본값으로 찍으면 카탈로그가 stamped 모드이고 스타터 모듈만 남는다 (board · payment 항목 없음)" bash -c "grep -q '\"mode\": \"stamped\"' '$A/capabilities.json' && has_path '$A' modules/time && ! has_path '$A' modules/board && ! has_path '$A' modules/payment"
check "찍은 프로젝트의 카탈로그 생성물이 맞다 (--check)" bash -c "cd '$A' && perl scripts/build-capabilities.pl --check"
check "찍은 프로젝트의 llms.txt 는 스켈레톤을 가리키고 빠진 모듈을 알려 준다 (이 프로젝트에 없는 것: board)" bash -c "grep -q 'kotlin-skeleton' '$A/llms.txt' && grep -q '이 프로젝트에 없는 것' '$A/llms.txt' && grep -q '^- board:' '$A/llms.txt'"
check "게시판으로 찍으면 board · board-jdbc 항목이 남고 결정표에 게시판 줄이 있다" bash -c "has_path '$H' modules/board && has_path '$H' modules/board-jdbc && grep -q '게시판' '$H/llms.txt' && ! grep -q '^- 결제' '$H/llms.txt'"
check "찍은 프로젝트의 설정 접두사가 새 이름이다 (acme.board)" bash -c "grep -q '\"acme.board\"' '$H/capabilities.json' && ! grep -q '\"skeleton\.board\"' '$H/capabilities.json'"
check "MySQL 로 찍으면 db-mysql 이 스타터 항목이고 db-postgresql 항목은 없다" bash -c "has_path '$C' modules/db-mysql && ! has_path '$C' modules/db-postgresql && perl -0ne 'exit(/\"starterModules\": \\[[^]]*db-mysql/ ? 0 : 1)' '$C/capabilities.json'"
check "샘플로 찍으면 app-sample 항목과 그 스크립트(dev-sample)가 남고 기본값으로는 없다" bash -c "has_path '$G' apps/sample && has_path '$G' scripts/dev-sample.sh && ! has_path '$A' apps/sample"
check "찍은 프로젝트에는 레시피 · 스켈레톤 도구가 없다 (new-project-recipe.md · new-project 스크립트 항목)" bash -c "test ! -e '$A/docs/new-project-recipe.md' && ! grep -q 'script-new-project' '$A/capabilities.json'"
check "찍은 프로젝트에는 프로젝트 둘 조합의 apps/api 시험이 없다 (스타터 + PostgreSQL 전제) — 기능은 남는다" bash -c "test -z \"\$(find '$A/apps/api/src/test' -name 'MultiProject*.kt' -o -name 'MultiProfile*Test.kt')\" && test -d '$A/modules/platform/src/main/kotlin'"
check "찍은 프로젝트에 카탈로그 생성기는 남는다 (scripts/build-capabilities.pl)" test -f "$A/scripts/build-capabilities.pl"
check "고른 모듈은 찍은 카탈로그의 starterModules 에 들어간다 — 찍은 apps/api 가 이미 가진 모듈이다 (job-queue-jdbc · storage-s3 · crypto)" bash -c "perl -0ne 'exit(/\"starterModules\": \\[[^]]*job-queue-jdbc[^]]*storage-s3/s ? 0 : 1)' '$B/capabilities.json' && perl -0ne 'exit(/\"id\": \"job-queue-jdbc\",[^}]*\"starter\": true/s ? 0 : 1)' '$B/capabilities.json'"
check "rename-skeleton.sh 의 이름은 rename 이 바꾸지 않는다 — 카탈로그와 문서가 실제 파일 이름을 가리킨다" bash -c "test -f '$A/scripts/rename-skeleton.sh' && has_path '$A' scripts/rename-skeleton.sh && grep -q 'scripts/rename-skeleton.sh' '$A/docs/minimal-composition.md'"
check "찍은 프로젝트에는 가드가 무는지 보는 CapabilitiesGuardsTest 가 없다 (스켈레톤의 모든 모듈을 전제한다) — 카탈로그 가드(CapabilitiesCatalogTest)는 남는다" bash -c "test -z \"\$(find '$A' -name CapabilitiesGuardsTest.kt)\" && test -n \"\$(find '$A' -name CapabilitiesCatalogTest.kt)\""

echo "== 11. 레시피(docs/new-project-recipe.md)의 kotlin 명령을 받아들이고 찍는다"
RECIPE_LIST="$TMP/recipe-commands.txt"
perl -0ne 'while (/<!-- kotlin-stamp: ([a-z0-9-]+) -->\s*```bash\n(.*?)\n```/gs) { print "$1\t$2\n" }' "$SRC/docs/new-project-recipe.md" > "$RECIPE_LIST"
[ "$(wc -l < "$RECIPE_LIST" | tr -d ' ')" -ge 3 ] && pass "레시피에 kotlin-stamp 예가 3개 이상 있다" || fail "레시피의 kotlin-stamp 예가 3개 미만이다"
RECIPE_DIRS=""
RECIPE_PLAIN=" "   # 옵션 없이 찍는 레시피 id (공백으로 감싼 목록)
while IFS="$(printf '\t')" read -r rid rcmd; do
  [ -n "$rid" ] || continue
  # 'scripts/new-project.sh <target> <pkg> <prefix> <Class> [옵션...]' — 대상 경로만 임시 폴더로 바꿔 그대로 부른다
  set -- $rcmd; shift 2   # 스크립트 경로 · 대상 경로를 뗀다 → <pkg> <prefix> <Class> [옵션...]
  expect_exit 0 "레시피 예 $rid: --dry-run 이 받아들인다" bash "$SCRIPT" --dry-run "$TMP/recipe-dry-$rid" "$@"
  [ ! -e "$TMP/recipe-dry-$rid" ] && pass "레시피 예 $rid: --dry-run 은 아무것도 만들지 않는다" || fail "레시피 예 $rid: --dry-run 이 폴더를 만들었다"
  expect_exit 0 "레시피 예 $rid: 실제로 찍는다" bash "$SCRIPT" "$TMP/recipe-$rid" "$@"
  check "레시피 예 $rid: 찍은 프로젝트의 카탈로그 생성물이 맞다" bash -c "cd '$TMP/recipe-$rid' && perl scripts/build-capabilities.pl --check"
  RECIPE_DIRS="$RECIPE_DIRS $rid"
  [ "$#" -le 3 ] && RECIPE_PLAIN="$RECIPE_PLAIN$rid "
done < "$RECIPE_LIST"

if [ "$MODE" = "--full" ]; then
  echo "== 10. 조합마다 ./gradlew build (순차)"
  build_composition() { # build_composition <dir> <이름>
    local dir="$1" name="$2" started ended
    started="$(date +%s)"
    if (cd "$dir" && ./gradlew build --console=plain > "$TMP/build-$name.log" 2>&1); then
      ended="$(date +%s)"
      pass "$name: ./gradlew build 통과 ($((ended - started))초)"
    else
      ended="$(date +%s)"
      fail "$name: ./gradlew build 실패 ($((ended - started))초) — 로그 마지막 줄:"
      tail -25 "$TMP/build-$name.log" | sed 's/^/      /'
    fi
  }
  build_composition "$A" "1-defaults"
  build_composition "$B" "2-modules"
  build_composition "$C" "3-mysql"
  build_composition "$F" "4-jooq"
  build_composition "$G" "5-sample"
  build_composition "$H" "6-board"
  build_composition "$PJ" "8-payment"
  build_composition "$J" "7-redis"
  build_composition "$AZ" "10-authz"
  build_composition "$DB" "11-dashboard"
  build_composition "$CP" "12-coupon"
  build_composition "$PT" "13-point"
  build_composition "$CM" "14-campaign"
  build_composition "$CT" "15-catalog"
  for rid in $RECIPE_DIRS; do   # 레시피의 작업 예 — 문서의 명령이 낡으면 여기서 깨진다 (stamp · dry-run 은 위에서 이미 했다)
    [ "${RECIPE_PLAIN#* $rid }" != "$RECIPE_PLAIN" ] && continue   # 위치 인자 뒤에 옵션이 없는 레시피 = 스타터 그대로 = 1-defaults 와 같은 구성이라 빌드는 반복하지 않는다
    build_composition "$TMP/recipe-$rid" "recipe-$rid"
  done
fi

echo
if [ "$FAILURES" -gt 0 ]; then
  echo "✗ $FAILURES 개 실패"
  exit 1
fi
echo "✓ all passed ($MODE)"
