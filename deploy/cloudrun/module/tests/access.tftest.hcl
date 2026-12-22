# Cloudflare Access 문(옵트인) — 공급자는 모의(실계정 없음).
mock_provider "google" {
  mock_resource "google_service_account" {
    defaults = {
      name  = "projects/acme-proj/serviceAccounts/acme@acme-proj.iam.gserviceaccount.com"
      email = "acme@acme-proj.iam.gserviceaccount.com"
    }
  }
}
mock_provider "random" {}
mock_provider "cloudflare" {}

override_data {
  target = data.google_project.this
  values = { number = "123456789012" }
}

variables {
  project_id            = "acme-proj"
  region                = "asia-northeast3"
  github_repository     = "acme-org/acme-api"
  cloudflare_account_id = "0123456789abcdef0123456789abcdef"
  cloudflare_zone_id    = "fedcba9876543210fedcba9876543210"
  app                   = yamldecode(file("tests/fixtures/app.yaml"))
}

run "off_by_default" {
  command = plan

  assert {
    condition     = length(cloudflare_zero_trust_access_application.admin) == 0 && length(cloudflare_zero_trust_access_policy.operators) == 0
    error_message = "access_allowed_emails 가 비면 Access 를 만들지 않는다"
  }
  assert {
    condition     = length(google_secret_manager_secret_version.access) == 0
    error_message = "꺼져 있으면 Access 비밀 판도 없다"
  }
}

run "on_locks_the_domain_to_the_listed_emails_and_fills_the_secrets" {
  command = apply

  variables {
    access_team_domain    = "acme.cloudflareaccess.com"
    access_allowed_emails = ["owner@example.com"]
    app = merge(yamldecode(file("tests/fixtures/app.yaml")), {
      secrets = concat(yamldecode(file("tests/fixtures/app.yaml")).secrets, [
        "ACME_ADMIN_ACCESS_AUD", "ACME_ADMIN_ACCESS_TEAM_DOMAIN", "ACME_ADMIN_ACCESS_ALLOWED_EMAILS",
      ])
      operator_only = concat(yamldecode(file("tests/fixtures/app.yaml")).operator_only, [
        "ACME_ADMIN_ACCESS_AUD", "ACME_ADMIN_ACCESS_TEAM_DOMAIN", "ACME_ADMIN_ACCESS_ALLOWED_EMAILS",
      ])
    })
  }

  assert {
    condition     = cloudflare_zero_trust_access_application.admin[0].domain == "acme.example.com"
    error_message = "Access 는 앱 호스트 전체를 잠근다"
  }
  assert {
    condition     = [for i in cloudflare_zero_trust_access_policy.operators[0].include : i.email.email] == ["owner@example.com"]
    error_message = "허용은 변수로 받은 메일뿐"
  }
  assert {
    condition = (
      google_secret_manager_secret_version.access["ACME_ADMIN_ACCESS_AUD"].secret_data == cloudflare_zero_trust_access_application.admin[0].aud
      && google_secret_manager_secret_version.access["ACME_ADMIN_ACCESS_TEAM_DOMAIN"].secret_data == "acme.cloudflareaccess.com"
      && google_secret_manager_secret_version.access["ACME_ADMIN_ACCESS_ALLOWED_EMAILS"].secret_data == "owner@example.com"
    )
    error_message = "앱이 토큰을 맞추는 값(AUD · 팀 도메인 · 메일)을 비밀 판으로 넣는다"
  }
}

run "on_without_declared_secrets_is_refused" {
  command = plan

  variables {
    access_team_domain    = "acme.cloudflareaccess.com"
    access_allowed_emails = ["owner@example.com"]
  }

  expect_failures = [cloudflare_zero_trust_access_application.admin]
}

run "on_without_a_team_domain_is_refused" {
  command = plan

  variables {
    access_allowed_emails = ["owner@example.com"]
  }

  expect_failures = [cloudflare_zero_trust_access_application.admin]
}

run "on_with_monitoring_opens_only_the_alert_relay_and_health_paths" {
  command = apply

  variables {
    access_team_domain    = "acme.cloudflareaccess.com"
    access_allowed_emails = ["owner@example.com"]
    discord_webhook_url   = "https://discord.example.com/api/webhooks/1/abc"
    app = merge(yamldecode(file("tests/fixtures/app-monitoring.yaml")), {
      secrets = concat(yamldecode(file("tests/fixtures/app-monitoring.yaml")).secrets, [
        "ACME_ADMIN_ACCESS_AUD", "ACME_ADMIN_ACCESS_TEAM_DOMAIN", "ACME_ADMIN_ACCESS_ALLOWED_EMAILS",
      ])
      operator_only = concat(yamldecode(file("tests/fixtures/app-monitoring.yaml")).operator_only, [
        "ACME_ADMIN_ACCESS_AUD", "ACME_ADMIN_ACCESS_TEAM_DOMAIN", "ACME_ADMIN_ACCESS_ALLOWED_EMAILS",
      ])
    })
  }

  assert {
    condition     = cloudflare_zero_trust_access_application.alert_relay[0].domain == "acme.example.com/_alert-relay"
    error_message = "bypass 는 경보 중계 경로에만 — Monitoring 웹훅은 Access 로그인을 못 한다(중계 Worker 가 Basic 토큰을 검사한다)"
  }
  assert {
    condition = (
      cloudflare_zero_trust_access_policy.alert_relay[0].decision == "bypass"
      && cloudflare_zero_trust_access_application.alert_relay[0].policies[0].id == cloudflare_zero_trust_access_policy.alert_relay[0].id
    )
    error_message = "중계 경로 애플리케이션은 bypass 정책 하나만 쓴다"
  }
  assert {
    condition     = cloudflare_zero_trust_access_application.health[0].domain == "acme.example.com${google_monitoring_uptime_check_config.api[0].http_check[0].path}"
    error_message = "업타임 체크가 부르는 health 경로를 연다 — 아니면 Access 가 막아 거짓 경보가 계속 온다"
  }
  assert {
    condition     = cloudflare_zero_trust_access_application.health[0].policies[0].id == cloudflare_zero_trust_access_policy.alert_relay[0].id
    error_message = "health 경로 애플리케이션도 bypass 정책 하나만 쓴다"
  }
  assert {
    condition = (
      cloudflare_zero_trust_access_application.alert_relay[0].app_launcher_visible == false
      && cloudflare_zero_trust_access_application.health[0].app_launcher_visible == false
    )
    error_message = "bypass 애플리케이션은 App Launcher 에 내놓지 않는다"
  }
}

run "monitoring_without_access_needs_no_bypass" {
  command = plan

  variables {
    discord_webhook_url = "https://discord.example.com/api/webhooks/1/abc"
    app                 = yamldecode(file("tests/fixtures/app-monitoring.yaml"))
  }

  assert {
    condition     = length(cloudflare_zero_trust_access_application.alert_relay) == 0 && length(cloudflare_zero_trust_access_application.health) == 0 && length(cloudflare_zero_trust_access_policy.alert_relay) == 0
    error_message = "Access 가 꺼져 있으면 bypass 도 만들지 않는다"
  }
}
