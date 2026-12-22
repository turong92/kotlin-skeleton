# Cloudflare Access 문(옵트인) — `access_allowed_emails` 가 비면 아무것도 만들지 않는다. 앱 쪽 짝: modules/admin-access-cloudflare.
#  1) Access 애플리케이션 하나가 앱 호스트 **전체**(화면 · API)를 잠근다 — 운영 전용 앱에만 켠다. 허용은 메일 목록.
#  2) 앱이 토큰을 맞추는 값(AUD · 팀 도메인 · 허용 메일)을 비밀 판으로 넣는다. 그릇은 선언(app.yaml)의 secrets + operator_only 가 만든다.

locals {
  access_on = length(var.access_allowed_emails) > 0
  access_secret_names = [
    for n in ["ADMIN_ACCESS_AUD", "ADMIN_ACCESS_TEAM_DOMAIN", "ADMIN_ACCESS_ALLOWED_EMAILS"] : "${local.prefix}_${n}"
  ]
}

resource "cloudflare_zero_trust_access_policy" "operators" {
  count      = local.access_on ? 1 : 0
  account_id = var.cloudflare_account_id
  name       = "${local.name} operators"
  decision   = "allow"

  include = [for e in var.access_allowed_emails : { email = { email = e } }]
}

resource "cloudflare_zero_trust_access_application" "admin" {
  count            = local.access_on ? 1 : 0
  account_id       = var.cloudflare_account_id
  name             = "${local.name} (${var.app.domain})"
  type             = "self_hosted"
  domain           = var.app.domain
  session_duration = "24h"

  policies = [{
    id         = cloudflare_zero_trust_access_policy.operators[0].id
    precedence = 1
  }]

  lifecycle {
    precondition {
      condition     = var.access_team_domain != ""
      error_message = "access_allowed_emails 를 주면 access_team_domain(<팀>.cloudflareaccess.com)도 있어야 한다."
    }
    precondition {
      condition     = length(setsubtract(local.access_secret_names, setintersection(toset(local.declared_secrets), local.operator_only))) == 0
      error_message = "Access 를 켜면 app.yaml 의 secrets 와 operator_only 에 ${join(" · ", local.access_secret_names)} 가 있어야 한다."
    }
  }
}

# 경보 중계와 업타임 체크(monitoring.tf)는 같은 호스트의 경로를 부르는데 Access 로그인을 못 한다 — 그 두 경로만 연다. 중계의 인증은 Worker 의 Basic 토큰 검사가 맡고, health 는 원래 인증 없는 경로다.
resource "cloudflare_zero_trust_access_policy" "alert_relay" {
  count      = local.access_on && local.has_monitoring ? 1 : 0
  account_id = var.cloudflare_account_id
  name       = "${local.name} alert relay bypass"
  decision   = "bypass"

  include = [{ everyone = {} }]
}

resource "cloudflare_zero_trust_access_application" "alert_relay" {
  count      = local.access_on && local.has_monitoring ? 1 : 0
  account_id = var.cloudflare_account_id
  name       = "${local.name} (${var.app.domain}${local.relay_path})"
  type       = "self_hosted"
  domain     = "${var.app.domain}${local.relay_path}"

  app_launcher_visible = false

  policies = [{
    id         = cloudflare_zero_trust_access_policy.alert_relay[0].id
    precedence = 1
  }]
}

resource "cloudflare_zero_trust_access_application" "health" {
  count      = local.access_on && local.has_monitoring ? 1 : 0
  account_id = var.cloudflare_account_id
  name       = "${local.name} (${var.app.domain}${var.app.api_prefix}/health)"
  type       = "self_hosted"
  domain     = "${var.app.domain}${var.app.api_prefix}/health"

  app_launcher_visible = false

  policies = [{
    id         = cloudflare_zero_trust_access_policy.alert_relay[0].id
    precedence = 1
  }]
}

resource "google_secret_manager_secret_version" "access" {
  for_each = local.access_on ? toset([for n in local.access_secret_names : n if contains(local.container_names, n)]) : toset([])
  secret   = google_secret_manager_secret.this[each.key].id
  secret_data = {
    (local.access_secret_names[0]) = cloudflare_zero_trust_access_application.admin[0].aud
    (local.access_secret_names[1]) = var.access_team_domain
    (local.access_secret_names[2]) = join(",", var.access_allowed_emails)
  }[each.key]
}
