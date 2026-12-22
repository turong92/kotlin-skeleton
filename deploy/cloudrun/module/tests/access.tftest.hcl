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
